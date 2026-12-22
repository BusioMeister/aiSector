# LastPlay.net: pełne wycofanie Redis — plan wykonawczy

## Status końcowy kodu: 100% — Netty i MongoDB

Gałąź `netty-migration` nie zawiera transportu zgodności, klienta Jedis,
starych kanałów, przełączników magazynów ani narzędzi uruchamiających Redis.
Oba pluginy używają wymaganego Netty/mTLS oraz MongoDB, a launcher uruchamia
wyłącznie izolowany układ Spawn / GameWest / GameEast. Zewnętrzne
subskrypcje `aisector:admin_chat`, `sector-border-init:*` i niepodłączony
zdalny `invsee` zostały wycofane. Lokalny edytowalny `/invsee`, border przy
wejściu oraz nieaktywne `/msg` i `/reply` zachowano.

Oba zbudowane JAR-y sprawdzono pod kątem klas Redis i Jedis. Próba
techniczna uruchomiła trzy sektory, zatrzymała i ponownie uruchomiła
GameWest, a następnie zatrzymała całość z `SAFE_SHUTDOWN_READY`.

Sprawdzenie rozgrywki przez Bifu jest odbiorem przed wdrożeniem, a nie
warunkiem usunięcia zależności z kodu. Produkcji nie przełączano.
Jednorazowy importer ze starszej wersji pozostaje w historii w commicie
`ab886e8`; nie jest potrzebny podczas uruchamiania. Poniżej zachowano
historyczny plan, checkpointy i dawne wartości licznika.

Cel: na koniec Redis nie jest potrzebny do startu, gry, administracji, migracji nowych danych ani zatrzymania LastPlay. Wszystkie komunikaty LastPlay między procesami idą po Netty. Trwałe dane zapisuje MongoDB; pliki świata i stan świata nadal należą do Paper. Lua i klucze Redis nie dostają imitacji na TCP — ich gwarancje odtwarzają operacje domenowe.

## Kontrakt wspólny dla wszystkich etapów

- **Połączenie:** Velocity nasłuchuje na prywatnym interfejsie, Paper sam się łączy. Standardowe mTLS, tożsamość certyfikatu przypisana do konfigurowalnego sektora i środowiska. Jedna aktywna generacja połączenia na sektor; stare połączenie nie może unieważnić nowej rejestracji. Nie używać tokenu Velocity modern forwarding jako poświadczenia Netty.
- **Protokół:** jawne ID typów, długość i limit ramki przed alokacją payloadu, wersja w ramce; dla RPC identyfikator żądania, deadline i wynik. Typy i pola wersjonowane w `shared`; klient Minecraft nie ma ścieżki do tego protokołu. Tożsamość sektora pochodzi z sesji, nie z dowolnej wartości w payloadzie.
- **Dostarczenie:** telemetria oraz obecność mogą nadpisywać stare snapshoty. Wiadomości jednorazowe wygasają zamiast odtwarzać się po reconnect. Polecenia i zmiany danych odróżniają odebranie ramki od potwierdzenia skutku. Ponowienie używa tego samego ID; ważny stan oparty jest na trwałej wersji, nie na pamięci procesu. Ograniczony bufor i czas wykonania; brak nieograniczonej kolejki przy awarii sektora.
- **Wątki:** event loop obsługuje I/O i małe dekodery; Paper API i świat na wątku Paper; Mongo na ograniczonej kolejce I/O; spóźniona odpowiedź nie trafia do nowej sesji gracza. Rozmiary dużych snapshotów ustalić na istniejących danych, przewidzieć limit 4 MiB dla obecnej ścieżki transferu i odrębne priorytety względem sterowania.
- **Porównanie:** podczas migracji można podłączyć nowy transport w trybie obserwacji, bez wykonania skutków. Pojedyncza aktywna ścieżka dostarcza wiadomości, przyznaje przedmioty i zapisuje stan. Po każdej fazie aktualizujemy ten plik i wykonujemy kolejny punkt, jeśli nie wymaga zmiany produkcyjnej lub danych bez kopii.

## Rejestr zamienników Redis

| Zastosowanie i punkt wejścia | Następca | Sprawdzenie przed wycięciem |
|---|---|---|
| `aisector:sector_stats`, `SectorStatsPublisher`, GUI sektora | `SectorTelemetry` po połączeniu sektora; Velocity trzyma ostatni pomiar z czasem odbioru | Zgodność TPS/RAM, stan niedostępny po wygaśnięciu. |
| `sector-online:*`, `aisector:global_playerlist_update`, `global:players`, `NameResolver` | Pełne snapshoty obecności i indeks aktywnych sesji w Velocity; offline rozpoznawany z Mongo, zachować dotychczasowe źródła rezerwowe | Wejście/wyjście, reconnect, rename, stare snapshoty, vanish. |
| `aisector:gui_data_request`, `aisector:gui_data_response:*` | RPC do Velocity, odpowiedź tylko do sektora i sesji pytającego | Stare lub zdublowane odpowiedzi nie otwierają GUI. |
| `aisector:packet` i `aisector:packet:<backend>` | Zastąpić każdy typ z `PacketRegistry` osobną operacją protokołu; w szczególności alerty, gildijne tagi, zadania teleportacji, pakiety invsee | Spis identyfikatorów i konsumentów zgodny z rejestracją obu pluginów. |
| `global:chat`, `aisector:death:announcement`, `aisector:admin_chat`, `aisector:guild:waypoint` | Przenieść komunikację backendową do typów Netty, np. czat, śmierć, alert, pomoc; filtry odbiorcy po aktualnym członkostwie, relacji i uprawnieniach. Osobny typ dla zewnętrznego czatu administracji | Pełna zgodność incognito, sojuszy, vanisha, śmierci, waypointu i listy odbiorców; brak dwóch dostarczeń w trybie porównawczym. |
| Pogoda, czas, `/core reload` | Broadcast Netty, wyniki per sektor, przeładowanie lokalnych komunikatów Paper i Velocity | Błąd jednego procesu rozpoznawalny, bez fałszywego sukcesu globalnego. |
| `aisector:vanish:state`, `aisector:vanish_update` | Trwała flaga istniejącego profilu, snapshot aktywnych graczy i przyrostowe zdarzenia Netty z wersjami | Zimny start, reconnect, zmiana uprawnienia obserwatora; aktualizacja jest prawdziwa tylko dla właściwej sesji. |
| `aisector:guild:changed`, `aisector:guild_deleted` i lease mutacji gildii/profilu w `GuildManager` i `UserManager` | Mongo: warunkowe zapisy z wersją i generacją, unikalność członkostwa/terytorium w źródle prawdy, ponawialne rozliczenie operacji przekrojowej. Netty rozsyła invalidacje; odbiorca odświeża z Mongo i odrzuca stare generacje | Wyścigi create/delete/recreate, przeniesienie lidera, zaproszenie, dwa sektory zapisujące prawa i równoczesna aktualizacja profilu. |
| `/ban`, `/banip`, `/unban`, `/banlist`, `/kick` i `BanLoginListener`: `ban:user:*`, `ban:ip:*`, `bans:users`, `bans:ips`, `ban_broadcast`, `ban_kick` | Mongo z unikatowym kluczem tożsamości i polem wygaśnięcia. Proxy sprawdza aktualny ban; rozłączenie i rozgłoszenie po zatwierdzonym zapisie. `/kick` bez trwałego bana jest oddzielnym RPC | Bany stałe i czasowe, kolizje re-ban/unban, login w czasie awarii bazy, import adresów i UUID tylko do właściwego środowiska. |
| `maintenance:enabled`, whitelist, `aisector:maintenance_toggle`, `aisector:maintenance_prepare` | Repozytorium ustawień i whitelist w Mongo, kontroler trybu wejścia w Velocity i zdarzenia Netty | Aktywna przerwa po restarcie, dotychczasowe uprawnienia, potwierdzony wpis w whitelist. |
| `aisector:shutdown:checkpoint`, hash ACK i odczyt przez `PlannedShutdown` | `BeginDrain`, `DrainAck`, `SaveCheckpoint`, `CheckpointAck`, `AbortDrain` z ID całej operacji i sektorem przypisanym do połączenia. Trwały wynik checkpointu, gdy jest potrzebny do odtworzenia; niepotwierdzony restart nie udaje certyfikowanego zapisu | Wszystkie blokady przed czerwonym odliczaniem, wszystkie zapisy przed kickiem; timeout anuluje przerwę. Ruch wewnątrz sektora działa. |
| `aisector:global_spawn`, `/setspawnsector`, `/spawn`, respawn | Ustawienie z wersją w Mongo; Netty unieważnia cache. Komendy i respawn korzystają z jednego walidowanego odczytu | Zmiana spawnu po reconnect, respawn bez otwartego klienta automatycznego, dotychczasowe ograniczenia Spawnu. |
| `aisector:tp_request`, `admin_tp_request`, `get_location_for_admin_tp`, `admin_location_response`, `tp_execute_local`, `tpa_request`, `tpa_accept`, `summon_request`, `sektor_request`, `send_request` | Celowane RPC Velocity↔Paper z weryfikacją właściciela sesji. Stan oczekującej prośby TPA przed akceptacją może wygasnąć; zaakceptowany transfer ma własny ID i stan trwały | `/tp`, `/s`, TPA, `/tppos`, `/home`, dom/baza gildii, kalkulacja ciepłego startu na GameWest/GameEast, brak bezpośredniego `/server`. |
| `sector-transfer`, `aisector:save_player_data`, `:ack`, `player:data:*`, `player:sector_transfer:*`, `player:transfer_save_request:*`, `player:final_teleport_target:*`, `player:force_sector_spawn:*`, `player:is_respawning:*` i towarzyszące tokeny | Jeden rekord transferu z obecną generacją sesji w Mongo; Netty koordynuje przygotowanie, przejęcie, potwierdzenie i odmowę. Zachować InstantTransfer, bez zmiany protokołu klienta | Awaria na każdym przejściu stanu, śmierć/reconnect, stary quit, warmup, opóźniony ACK, snapshot z lotem i aktywnym hotbarem. |
| `player:pending_backup:*`, `restore_claim`, operacje przed/po śmierci | Wersjonowane żądanie odtworzenia i warunkowy claim w Mongo; Netty budzi aktualny sektor gracza. Wznowienie ma odróżniać „nie zastosowano” od „wynik niejednoznaczny” | Podwójne kliknięcie, próba przywrócenia do starej sesji, restart pomiędzy zapisem a aplikacją, stary format backupu. |
| `pm_disabled:*`, `/wyjebane`, nieaktywne ścieżki `ReplyCommand` | Przenieść preferencję do profilu z atomowym przełączeniem. Usunąć zależność martwej ścieżki od Redis, zachować `/msg` i `/reply` nieaktywne | Odczyt po transferze i restarcie; brak rejestracji niezamówionych komend. |
| `invsee_request`, `invsee_get_data`, `sector-border-init:*` | Wyspecjalizowane operacje Netty: zdalny invsee z właścicielem sesji i zgodnym zakresem edycji; `BorderInitialize` ograniczony do przypisanego sektora i konkretnego gracza | Zweryfikować zewnętrznych producentów. Każdy nadal używany integrator przechodzi na nowy endpoint; adapter przejściowy znika przed ogłoszeniem końca. |

Przed usunięciem adapterów ponownie przeskanować kod, POM-y, zasoby,
konfiguracje, oddzielne `build-support/shared`, eksport `aiSector/workspace`,
fork i skrypty runtime. Objąć `jedis`, `JedisPubSub`, wszystkie `redis.call`,
literały i generatory kluczy, zmienne `AISECTOR_REDIS_*` i polecenia WSL/Redis.
Nieaktywne kanały usuwać dopiero po odnotowaniu dowodu braku aktywnego
konsumenta. Import offline jest jednorazowym narzędziem migracyjnym,
nie częścią nowego runtime. Skrypty mają wykrywać gotowość endpointu Netty
i wszystkich wymaganych sektorów, zamiast liczyć subskrybentów Redis.

## Prace pozostałe poza Redis i ich bramki

1. **Świat i transfer:** wydzielić routing, politykę wejścia i odzyskiwanie
   od `NetworkListener` / `SectorManager`. Porównać opóźnienia lądowania
   i przygotowania chunka; zachować border, lot i przycisk na suchej gąbce.
2. **Gracz:** jedna reprezentacja snapshotu i reguły własności zapisu.
   Zgodność przedmiotów PDC i starych backupów, antylogaut, vanish,
   obsługa śmierci, XP, latanie, domy i ranking. Utrzymać dotychczasowe
   uprawnienia i zachowanie czterech kolumn TAB.
3. **Gildie i gameplay:** indeksy zapytań i ewentualny indeks cuboidów po
   pomiarze; nie zmieniać Y50, stref, praw, generatorów, `/ci`, `/clear`,
   magazynu, zbiórek, `[LOCK]`, LogBlock i ustalonych reguł PvP przy okazji
   zmiany transportu. Regeneracja nadal „W planach”.
4. **Build i platforma:** aktualizacje JDK/Paper/Velocity/PacketEvents/Via/Fork
   w osobnych commitach z matrycą kompatybilności. Jedna wersja `shared`,
   synchronizacja eksportu i buildów samodzielnych, CI dla obu pluginów,
   przykładowe konfiguracje i uporządkowanie narzędzi headless. Backendy
   nadal odseparowane od publicznego proxy; local premium/offline nie
   współdzielą baz, profili ani tożsamości połączeń.
5. **Wydajność:** porównywać p50/p95 transferów, MSPT, ruch i kolejki na
   tej samej wersji i konfiguracji. Porównanie transportów bez klienta gry,
   potem uruchomienie lokalnego runtime i ręczna gra użytkownika. Nie
   deklarować przyspieszenia przed pomiarem.

## Realizacja i wznowienie

1. **M0 — inwentaryzacja statyczna**: gotowy powyższy rejestr. Do dopięcia:
   konkretni właściciele zewnętrznych integracji i pomiar porównawczy.
2. **M1 — protokół i telemetria**: zacząć od kodeka statystyk z testami
   porcjowania TCP i limitów. Dalej połączenia Paper→Velocity z mTLS,
   reconnect i cache telemetrycznym. Najpierw porównanie wyniku obok
   Redis, następnie przełączenie źródła GUI. Żadnego zapisu rozgrywki.
3. **M2 — komunikaty, obecność i GUI**: przeprowadzić pierwsze sześć wierszy
   tabeli partiami. Sprawdzić routing i odbiorców przed przełączeniem.
4. **M3 — administracja i trwały stan**: repozytoria guild/profile,
   ban/whitelist, spawn, restore oraz drain. Próbna migracja, jedna ścieżka
   zapisu, audyt zgodności i test przywrócenia kopii.
5. **M4 — transfer i teleporty**: formalna maszyna stanów i testy awarii
   bez Minecrafta; porównanie staging, potem ręczna macierz gry. Starego i
   nowego protokołu transferu nie mieszać w tej samej sesji.
6. **M5 — całkowite wycięcie Redis**: nowe wersje integratorów, brak Redis
   w testowym środowisku i w zależnościach obu produkcyjnych JAR-ów.
   Test start/stop, restart sektora, gameplay, migracja i rollback. Release
   publiczny po potwierdzeniu kopii i ręcznej próbie. Redis `6379` nietknięty.

Po każdej fazie zapisać zweryfikowany zakres, pominięte testy i następny
plik/krok. Zmiany kodu i testy poza istniejącymi światami nie wymagają
zatwierdzania pojedynczych faz. Nie zmieniać publicznej konfiguracji ani
nie uruchamiać botów lub klientów gry. Zgoda na refaktor nie jest zgodą na
publiczne przełączenie danych lub nadpisanie istniejących światów.

### Punkt wznowienia — 20.12.2026

Pierwsza część M1 gotowa: `SectorWire` i `SectorTelemetry` w
`shared/src/main/java/ai/aisector/shared/net/`. Pierwszy typ to ramka
statystyk: długość 32-bit, wersja 1, ID typu 1, TPS `double` i zajęty heap
w MiB `long`, w kolejności sieciowej. Zakres prototypu to wyłącznie małe
ramki telemetryczne; identyfikacja sektora nie jest częścią payloadu.
Netty 4.2.22.Final jest izolowany przy pakowaniu obu pluginów. Pełny
`clean verify` przeszedł: 166 testów, w tym 6 nowych testów kodeka i
rzeczywistego TCP na loopbacku bez uruchamiania Minecrafta.

### Kontynuacja — statystyki i obecność

Prywatny nasłuch Velocity i klient Paper są podpięte w kodzie. Tożsamość
sektora pochodzi z przypisania jego certyfikatu klienta, a Paper weryfikuje
nazwę hosta proxy. Testy obejmują rzeczywiste mTLS, obcy certyfikat w
zaufanym zbiorze, niewłaściwą nazwę proxy, restart nasłuchu oraz snapshoty
obecności w obu kierunkach. Tryb `shadow` pozwala porównać obie ścieżki bez
zmiany zachowania dla graczy; `netty` odłącza Redis dla statystyk
(`aisector:sector_stats`) i obecności (`sector-online:*`,
`aisector:global_playerlist_update`). Instrukcja jest w `aiSector/SECTOR_LAYOUT.md`.
Przy braku konfiguracji nadal działa Redis. Kopii offline i produkcji
nie uruchamiano ani nie przełączano.

Wiadomość 2 w wersji 1 transportu: liczba graczy 32-bit, następnie dla
każdego bajt długości i nick ASCII. Limit Paper → Velocity 1000 graczy
sektora, Velocity → Paper 65 536 nicków ogółem. Ścieżka identyfikacji UUID
`global:players` jest odrębna i nadal wymaga migracji.

### Kontynuacja — odczyty, operacje administracyjne i pierwsze zapisy Mongo

- **M2 częściowo:** w trybie `netty` GUI sektora i wyszukiwanie UUID online
  wywołują celowane żądanie z identyfikatorem i limitem czasu. Odpowiedź
  sektorowego GUI sprawdza sesję gracza. Pogoda, czas, przeładowanie
  komunikatów, śmierć i `/ppa` przechodzą przez typowane, ograniczone
  rozgłoszenia; potwierdzają zlecenie dostarczenia, nie wykonanie we
  wszystkich światach. Powiadomienia o zmianie i usunięciu gildii również
  mają trasę Netty; zapisy gildii nadal używają blokad Redis, a odtworzenie
  cache po utracie zdarzenia wymaga osobnego sprawdzenia. Czat pozostał na
  starej ścieżce.
- **M3 częściowo:** `/kick` i sterowanie whitelistą/przerwą mogą odbierać
  polecenie po Netty. W planowanym zatrzymaniu Netty zastępuje komunikaty
  i hash `aisector:shutdown:checkpoint:<id>`. Każdy ACK jest związany z
  uwierzytelnionym sektorem, identyfikatorem próby i fazą. Proxy nadal
  wymaga wszystkich trzech potwierdzeń przed odliczaniem i przed
  rozłączeniem. Test połączenia potwierdza kierowanie i odpowiedź; pełny
  scenariusz zapisu trzech Paper pozostaje do sprawdzenia.
- **M3 częściowo:** Mongo może przejąć globalny spawn, preferencje PM,
  bany UUID/IP i ustawienia whitelisty/przerwy. Wybór źródła jest
  konfigurowalny w okresie migracji, ze starymi domyślnymi wartościami.
  Izolowany Mongo 8.2 potwierdził restart zasobów, bezpieczny bootstrap
  spawnu, serię równoległych przełączeń PM, bany z wygaśnięciem i ponownym
  banem, whitelistę oraz przerwę. Dane istniejącej sieci nie były
  importowane. Nawet przy banach Mongo login nadal rozlicza stary klucz
  transferu gracza w Redis. `/msg` i `/reply` nadal są nieaktywne.

Weryfikacja: `clean verify` — 174 testy; `NettyMigrationMongoSmoke.java`
na świeżej bazie na lokalnym losowym porcie, bez połączenia z Redis,
światami ani klientem gry. Test na całym runtime offline bez Redis nie
jest zaliczony. W bieżącym środowisku nie znaleziono wcześniej używanej
kopii offline (`lastplay-manual-fz565zsc`) w katalogu runtime; samo
odzyskanie kopii nie wystarcza do wyłączenia Redis przed ukończeniem M4.

### Kontynuacja — ręczna kopia offline i początek M4

- Na osobnej świeżej kopii offline (`127.0.0.1:25575`) użytkownik
  potwierdził test ręczny Minecraft 26.3. Logi potwierdziły trasę
  Spawn → GameEast → GameWest → GameEast i trzy połączenia Netty.
  Następnie kopia osiągnęła `SAFE_SHUTDOWN_READY` i zamknęła usługi.
  Ten przebieg nadal używał osobnego Redis do transferów.
- `/sektor <gracz>` w trybie `netty` odczytuje bieżącą trasę z Velocity
  przez RPC i odsyła odpowiedź do wywołującego na swoim Paper.
- `LASTPLAY.cmd` uruchamia odizolowaną kopię z folderu `run/lastplay-offline`
  i otwiera panel na `127.0.0.1:8787`. Gotowość proxy obejmuje odebranie
  telemetrii z wszystkich trzech sektorów. Wyłączenie sektora podczas
  pracy proxy korzysta ze wspólnego checkpointu i pozostawia proxy
  wyłączone do ponownego uruchomienia całej trójki. Ta kopia nadal
  korzysta z osobnego Redis; launcher produkcyjny nie został zmieniony.
  Sprawdzono rzeczywisty start przez CMD, wyłączenie i ponowne włączenie
  GameEast oraz zatrzymanie całości z `SAFE_SHUTDOWN_READY`.
- `SectorTransfers` w Mongo wprowadza jeden slot na gracza, z UUID
  operacji oraz sesji źródłowej i docelowej. Warunkowe przejścia
  `PREPARED → ROUTING → CLAIMED → COMPLETED` uniemożliwiają podwójne
  przejęcie. Anulowanie nie przejmuje już zajętego transferu. Stan
  końcowy usuwa snapshot, ale zachowuje identyfikator wymagany do
  utworzenia kolejnej operacji. Nierozstrzygnięte transfery nie wygasają.
  Izolowana próba Mongo sprawdza konkurencyjne przejęcie, restart,
  nieaktualne sesje, anulowanie i ponowiony komunikat. Repozytorium
  nie jest jeszcze źródłem danych bieżącej ścieżki gry.

### Kontynuacja — Netty przejmuje dyspozycję transferu

- Paper najpierw zapisuje jeden snapshot w dotychczasowym magazynie.
  W trybie `netty` nie publikuje `sector-transfer`: wysyła do Velocity
  wyłącznie UUID gracza, ID operacji, sektor docelowy i typ wyjścia.
  Velocity porównuje źródło z certyfikatu z bieżącym połączeniem gracza
  i odbiera snapshot warunkowo. Późny błąd transportu może wyczyścić
  wyłącznie rekord jeszcze nieprzejęty i tylko niezmienione dane.
  Redis i `shadow` zachowują poprzedni kanał.
- `/alert` w `netty` używa osobnego rozgłoszenia; w `redis` i `shadow`
  pozostaje dotychczasowy pakiet. Historyczny launcher wykrywa gotowość
  Netty bez subskrypcji na `sector-transfer`.
- `/tpa` i `/tpaccept` w `netty` mają uwierzytelniony sektor nadawcy.
  Velocity kieruje rozgrzewkę lokalną lub międzysektorową do sektora
  gracza i wysyła powiadomienia bez Redis. Docelowy Paper sprawdza UUID
  przed uruchomieniem rozgrzewki. Subskrypcje i pakiety TPA pozostają
  tylko w trybie `redis` i `shadow`. Po przełączeniu na inny sektor
  obowiązuje jeszcze stara ścieżka przechowania snapshotu.
- Zdalne `/tp` ma celowany odczyt lokalizacji z Netty. Odpowiedź jest
  jednorazowa i przypisana do UUID operacji, obu graczy i ich aktualnych
  połączeń z sektorami. `/s` i `/send` również przekazują zlecenie do
  Velocity po Netty. W tych trzech komendach rezerwacja celu,
  zapis na żądanie proxy i końcowy transfer stanu pozostają
  na dotychczasowej ścieżce.
- Weryfikacja: 175 testów Maven; mTLS potwierdza, że asynchroniczne
  przejęcie nie blokuje innych żądań. Izolowany Redis potwierdza wyścig
  przejęcie–anulowanie, izolację od starego kanału oraz nienadpisanie
  nowszego snapshotu. Kopia headless bez klienta potwierdziła jedno
  `/alert` na każdym z trzech sektorów, brak subskrybenta `sector-transfer`
  i `SAFE_SHUTDOWN_READY`. Przejście granicy, TPA i zdalne `/tp` po tych
  zmianach wymagają jeszcze próby ręcznej klientem 26.3.

**Następny punkt wykonawczy:** użyć trwałego `SectorTransfers` dla pojedynczej
trasy przez granicę, od zapieczętowania stanu w `SectorManager`, przez
przejęcie w `NetworkListener`, po potwierdzony zapis przed zdjęciem
blokady w `PlayerDataListener`. Wariant InstantTransfer czyta cel już
w `AsyncPlayerSpawnLocationEvent`, zanim nastąpi `PlayerJoinEvent`;
odczyt musi sprawdzić sektor i operację. Przed przełączeniem obsłużyć
przerwany `CLAIMED`: trzeba rozróżnić zapis docelowy już wykonany od
samej próby zastosowania. Samo wygaśnięcie nie może odblokować ponownej
aplikacji ekwipunku. Dopiero potem przenieść respawn i osobną ścieżkę
zapisu na żądanie proxy (`/tp`, TPA, `/s`) oraz oczekujące backupy.
Blokady gildii, vanish, integracje i Redis w narzędziach startowych
pozostają otwarte. Import banów, whitelisty i preferencji oraz próba
cofnięcia przełączenia są wymagane przed użyciem w istniejącej sieci.

### Kontynuacja — zapisy na żądanie proxy, vanish i oczekujące backupy

- Żądanie zapisu przed teleportem administracyjnym i potwierdzenie
  sukcesu albo odmowy idą w `netty` przez prywatny kanał. Proxy wiąże
  oczekujący zapis z połączeniem gracza i sektorem źródłowym; obca
  lub nieaktualna odpowiedź nie rozpoczyna przełączenia. Velocity
  powiadamia źródłowy sektor o anulowaniu po warunkowym usunięciu
  danych danej operacji. Redis nadal przechowuje token, lokalizację
  i snapshot, ale jego kanały zapisu i anulowania pozostają w starym
  trybie.
- W `netty` sieciowy widok `/v` nie odczytuje ani nie publikuje Redis.
  Velocity przyjmuje pełny snapshot każdego aktualnego połączenia
  sektora, potwierdza przypisanie UUID do sektora i rozgłasza wspólną
  listę. Po reconnect stan się odtwarza; trwała flaga istniejącego
  profilu pozostaje w Mongo. `aisector:admin_chat` bez zmian.
- Opcjonalne `backups.pending-storage: mongo` zastępuje
  `player:pending_backup:*` jednym warunkowym zapisem na dokumencie
  śmierci. W danej chwili możliwy jest jeden oczekujący odbiór na UUID.
  Ekwipunek przejmuje jedna sesja po lądowaniu, przed odblokowaniem
  gracza. Awaria z niejednoznacznym wynikiem pozostawia oryginał i
  znacznik rozliczenia, żeby restart nie nałożył backupu drugi raz.
- Weryfikacja: 176 testów Maven, prawdziwy mTLS z wyczyszczeniem
  starej listy vanish po ponownym połączeniu, izolowany Mongo z
  konkurencyjnym odbiorem i restartem, izolowany Redis z warunkowymi
  zapisami i odmowami podczas przełączenia transportu. Próby ręczne
  przełożone.

**Następny obszar:** zastąpić token i snapshot granicy magazynem
`SectorTransfers` wraz z jednoznacznym potwierdzeniem zapisu na sektorze
docelowym. Przenieść trwałe rozliczenie anulowania, sesje i odzyskiwanie przed usunięciem
Redis z launcherów. Integracje zewnętrzne i blokady gildii pozostają
oddzielnymi etapami.

### Kontynuacja — trwała granica GameWest ↔ GameEast

- Opt-in `sector-transfers.mongo-seams` przenosi snapshot i odbiór
  przejścia granicy do `sector_transfers`. Velocity wydaje generację
  aktualnego połączenia, zatwierdza tylko zgodny rekord i pozostawia
  InstantTransfer jako mechanizm przełączenia klienta. Przy aktywnej
  trwałej operacji sektor docelowy nie czyta danych wejściowych z Redis.
- Paper zapisuje identyfikator operacji razem z ekwipunkiem w danych
  gracza i odczytuje ten znacznik z aktualnego pliku NBT przed
  potwierdzeniem zakończenia. Rozłączenie przed aplikacją pozwala
  następnej sesji przejąć snapshot. Po przerwaniu połączenia Velocity
  kieruje aktywną operację do jej GameWest/GameEast; Paper potwierdza
  zapis z istniejącego znacznika bez ponownego nakładania ekwipunku.
  Niejednoznaczny zapis pozostaje w `CLAIMED` do rozliczenia. Trasy
  Spawnu, śmierć i żądania administracyjne są poza tym przełączeniem.
- Tagi gildii dla lokalnego widza są w `netty` nakładane bezpośrednio
  na jego tablicę wyników. Reguły sojuszy i incognito pozostają w Paper.
- Weryfikacja: automatyczne testy odczytu aktualnego NBT (odrzucenie
  zapisu starego lub innej operacji), izolowany Mongo z ponownym
  przejęciem i blokadą poprzedniej sesji, rzeczywisty start kopii
  headless z włączonym opt-in, brak subskrypcji trzech kanałów transferu
  Redis oraz `SAFE_SHUTDOWN_READY`. W kopii wciąż działał techniczny
  Redis pozostałych funkcji. Próba ręczna przejścia granicy pozostaje
  odłożona.

**Następny punkt wykonawczy:** utrwalić respawn i transfery warmup w tym
samym magazynie, po zdefiniowaniu zasad dla awarii lądowania losowego
i wejścia na Spawn. Następnie przenieść żądania administracyjne i
sprawdzenie starych snapshotów w logowaniu; niezależnie domknąć blokady
gildii, odtwarzanie cache i potwierdzone integracje zewnętrzne.

### Kontynuacja — blokady gildii i powrót spójności cache

- `guilds.lock-storage: mongo` kieruje blokadę tworzenia terytorium
  oraz wspólną blokadę zapisu gildii i członkostwa do
  `guild_write_locks`. Blokada nie wygasa pod wstrzymanym procesem;
  zwolnić ją może tylko właściciel z dokładnym tokenem. Jeżeli proces
  padnie przy trzymanej blokadzie, najpierw trzeba rozliczyć operację
  przy zatrzymanych sektorach. Domyślne `redis` pozostaje bez zmian.
- W trybie `netty` Paper co około 30 sekund porównuje generacje i
  wersje gildii z Mongo. Dociąga brakujące zmiany po utracie zdarzenia
  i poprawia członkostwo online. Nie zastępuje hurtowo pamięci lokalnej
  ani nie nadpisuje zapisów w toku.
- Po udanym `/setspawnsector` Netty unieważnia widok spawnu używany
  przez respawn. Sektory ponownie czytają aktywny magazyn, nawet gdy
  starszy odczyt był w toku. Odczyt okresowy pozostaje ścieżką
  odtworzenia po utracie zdarzenia.

### Kontynuacja — kopia offline bez procesu Redis

- Mongo przechowuje transfery granicy, respawn z ekwipunkiem po śmierci,
  wyjście przyciskiem ze Spawnu, przejścia po odliczaniu i zdalne
  `/tp`, `/s`, `/send`. Velocity wysyła żądanie zapisu administracyjnego
  do właściwej sesji Paper; pusta rezerwacja nie pozwala rozpocząć połączenia.
  Przy braku bezpiecznego miejsca w grze nierozpakowany snapshot wraca
  z graczem na Spawn.
- `LASTPLAY_NO_REDIS=1` uruchamia izolowane `run/lastplay-no-redis`.
  Velocity oraz wszystkie Paper używają Netty i MongoDB; launcher nie
  uruchamia Redis, nie tworzy dla niego poświadczeń i nie potrzebuje WSL.
  Próba techniczna bez klienta uruchomiła wszystkie trzy sektory i
  zakończyła się `SAFE_SHUTDOWN_READY`. Wykonanie rozgrywki pozostaje
  ręcznym etapem akceptacji.
- Nadal pozostają: import trwałych danych istniejącej sieci, usunięcie
  warstwy zgodności i Jedis, przełączenie integracji zewnętrznych oraz
  obsługa operacyjna niejednoznacznych transferów i blokad. Zewnętrzni
  konsumenci `aisector:admin_chat`, `sector-border-init:*` i zdalnego
  `invsee` nie są potwierdzeni; potrzebne są informacje od Bifu.

### Kontynuacja — domyślny launcher i próba importu

- `LASTPLAY.cmd` używa bezpośrednio `run/lastplay-no-redis`, bez
  przełącznika środowiskowego. Launcher nie ma już operacji startu,
  zapisu, kontroli portu ani zatrzymywania Redis.
- `tools/runtime/ImportLastPlayRedis.java` przenosi na zatrzymanych
  kopiach globalny spawn, whitelistę ze stanem przerwy, preferencje PM
  i aktywne bany. Podgląd nie zapisuje danych, a właściwy import nie
  nadpisuje Mongo. Aktywne snapshoty, backupy oraz blokady trzeba
  rozliczyć przed przełączeniem. Nie wykonano importu produkcyjnego.

### Kontynuacja — stan po awarii i nieśledzone przejścia

- W trybie bez Redis proxy odrzuca `/server` i wymaga autoryzacji każdej
  zmiany backendu. Po ponownym wejściu Mongo rozstrzyga również terminalne
  operacje, niezależnie od tego, czy proxy zdążyło zapisać preferowany sektor.
- `InspectLastPlayRecovery.java` raportuje oczekujące operacje na kopii
  i może domknąć dokładne `CLAIMED` tylko z potwierdzeniem w aktualnym `.dat`
  właściwego sektora. Używa tej samej walidacji co Paper i warunkowego
  zapisu w Mongo. Bez potwierdzenia nie ponawia ekwipunku i nie zwalnia
  niejednoznacznych blokad gildii ani backupów.
- Paper zapisuje identyfikator backupu i odbioru razem z ekwipunkiem.
  Po restarcie odczytuje to potwierdzenie i zamyka dokładne oczekujące
  żądanie Mongo bez odtwarzania przedmiotów. Odbiór bez potwierdzenia
  pozostaje w raporcie.
- Próba offline wykonała zapis całej sieci i zatrzymała GameWest,
  wznowiła Spawn i GameEast, uruchomiła proxy dopiero po przywróceniu
  GameWest i ponownie zakończyła się `SAFE_SHUTDOWN_READY`. Port
  testowego Redis pozostał zamknięty.

### Licznik migracji — 89% wykonane, 11% do zrobienia

To szacunek zakresu według ważonych etapów. Wagi odzwierciedlają ryzyko
i nakład prac; nie są pomiarem czasu ani procentem limitu sesji.
„Zrobione” obejmuje również sprawdzone ścieżki opt-in, które nie są
jeszcze włączone w istniejącej sieci.

| Obszar | Waga | Zrobione | Pozostało |
|---|---:|---:|---:|
| Transport Netty, mTLS, ograniczenia i ponowne połączenie | 15 | 15 | 0 |
| Telemetria, obecność, odczyty sektorów i checkpoint wyłączenia | 10 | 10 | 0 |
| Komendy, zdarzenia i routing pakietów | 12 | 11 | 1 |
| Dane trwałe: spawn, moderacja, przerwa, PM i backupy | 13 | 13 | 0 |
| Transfer szczegółowego stanu, respawn i odzyskiwanie | 25 | 24 | 1 |
| Spójność gildii, blokady, cache i rozliczanie awarii | 10 | 8 | 2 |
| Integracje zewnętrzne (`invsee`, czat admina, inicjalizacja borderów) | 5 | 0 | 5 |
| Importy, wycięcie Jedis/Redis i pełna akceptacja kopii offline | 10 | 8 | 2 |
| **Razem** | **100** | **89** | **11** |

Bramka 100%: oba pluginy i launcher uruchamiają kopię offline bez Redis,
gracz przechodzi scenariusze 26.3, a zapis i zatrzymanie trzech sektorów
kończą się `SAFE_SHUTDOWN_READY`; rozliczone są importy i zewnętrzni
konsumenci, a oba pluginy można zbudować bez Jedis.

Zabezpieczenie kopii testowej: przed przejściem w trybie Mongo Velocity
potwierdza obsługę tego trybu na aktualnych połączeniach obu sektorów.
Po reconnect wymaga świeżej telemetrii z nowego połączenia.
`LASTPLAY.cmd` używa danych osobnej kopii. Macierz komend dla testu
ręcznego jest w `aiSector/WORKSPACE.md`.
