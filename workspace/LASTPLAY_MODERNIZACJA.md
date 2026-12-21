# LastPlay.net — plan modernizacji

Stan odniesienia: 20.12.2026, aiSector `542ab31`, VelocityPlugin `6e0fcb5`.
Zakres: `shared`, aiSector na Paper, VelocityPlugin, fork InstantTransfer,
bazy i uruchamianie sieci Spawn / GameWest / GameEast. Szczegółowa lista prac,
warunki zakończenia i punkt wznowienia: [LASTPLAY_NETTY_MIGRACJA.md](LASTPLAY_NETTY_MIGRACJA.md).
Stan docelowy nie wymaga Redis ani adaptera Redis.

## 1. Architektura docelowa

**Netty przenosi komunikaty i żądania między procesami. MongoDB przechowuje
stan, który ma przeżyć restart. Velocity pozostaje właścicielem routingu
graczy; Paper pozostaje właścicielem świata i bieżącego stanu rozgrywki.**

```text
Klient 26.3 ── protokół Minecraft ── Velocity / InstantTransfer
                                      │
                                      ├── Netty ── Paper Spawn
                                      ├── Netty ── Paper GameWest
                                      └── Netty ── Paper GameEast

Velocity i Paper ── repozytoria danych ── MongoDB
Integracje zewnętrzne ── dedykowane operacje Netty
```

Backendy nawiązują po jednym trwałym połączeniu sterującym do Velocity.
Dla trzech sektorów zacząć od koncentratora w istniejącym pluginie proxy,
bez osobnego mikroserwisu i bez połączeń każdy-z-każdym. Awaria proxy nadal
jest punktem awarii rozgrywki; stan przywracany z bazy nie zastępuje wysokiej
dostępności proxy. Jeżeli sieć dostanie drugie proxy, wtedy rozdzielić
rejestr sesji i trasowanie, zamiast zakładać dziś większą topologię.

Netty nie zastępuje Redis `SET NX`, Lua, TTL ani trwałych rekordów. Usuwamy
zależność moduł po module. Rozwiązanie Bifu warto porównać, kiedy będzie
dostępny kod lub opis protokołu, szczególnie pod kątem routingu, potwierdzeń
i awarii; jego zachowanie nie jest tu założeniem.

### Kontrakt transportu

- Własne, wersjonowane typy komunikatów w `shared`. Do porównania w prototypie:
  Protobuf jako docelowy format i istniejące JSON jako punkt odniesienia.
  Jawna długość ramki, limit per typ, identyfikator żądania, wersja protokołu,
  cel i termin wykonania. Sesja połączenia określa tożsamość wysyłającego
  sektora; brak dowolnego wykonania komend z sieci.
- Prywatne nasłuchiwanie, osobna tożsamość backendów, standardowy mTLS
  z gotowej biblioteki i jawne reguły dostępu per rodzaj operacji.
  Kanał sterujący i Minecraft modern forwarding są niezależne. Oddzielne
  adresy, bazy i poświadczenia dla kopii offline i sieci publicznej.
- Heartbeat, ponowne łączenie z narastającym opóźnieniem, numer generacji
  połączenia i pełny snapshot obecności po reconnect. Wygasłe żądania
  kończą się błędem; powtórzenie nie może wykonać akcji drugi raz.
- Limity kolejki i pracy, jawne odrzucanie przy przeciążeniu. Statystyki
  można scalać, operacje krytyczne mają pierwszeństwo i limit czasu. Gdy
  pomiary pokażą blokowanie sterowania przez duże snapshoty, wydzielić im
  osobne połączenie. Wątek Netty nie wykonuje Bukkit API ani zapytań do bazy.

## 2. Kolejność edycji

| Etap | Zmiana | Warunek przejścia dalej |
|---|---|---|
| **0. Audyt i pomiar** | Uzupełnić `REDIS_PROTOCOL.md` o faktycznych producentów, konsumentów, klucze, TTL, Lua i aktualne eventy gildii. Zmierzyć przepływ od zapisu gracza do docelowego sektora, TPS/MSPT, kolejki i czasy Mongo. Potwierdzić zapis bazy i odtwarzanie kopii. | Każdy kanał ma przypisany cel i własność danych, istnieje pomiar bazowy. |
| **1. Warstwa transportu** | W `shared` dodać kontrakt komunikatów i transportów. Podpiąć obecne Redis Pub/Sub jako adapter, dodać Netty i testy integracji na poziomie usług. Wybrać wersję Netty po sprawdzeniu zgodności ładowania klas w Paper i Velocity; nie nadpisywać bibliotek używanych przez protokół Minecraft. | Oba transporty działają na tym samym kontrakcie, wersję da się wybrać konfiguracją. |
| **2. Ruch niskiego ryzyka** | Najpierw statystyki TPS/RAM, status sektorów i snapshoty obecności. Dalej czat, `/g alert`, `/ppa`, komunikaty śmierci, pogoda i czas. Przenieść invalidacje cache profili i gildii z odświeżaniem po reconnect. | W trybie porównawczym sprawdzone treść, odbiorcy i kolejność; tylko jedna ścieżka dostarcza komunikaty graczom. |
| **3. Komendy i kontrolowane wyłączenie** | Przenieść odczyt lokalizacji, TPA i żądania operatorskie na celowane RPC, początkowo z obecnym transferem pod spodem. Przenieść sekwencję przerwy: blokady, wszystkie ACK przed odliczaniem, wszystkie potwierdzenia zapisu przed rozłączeniem. | Dwukrotne żądanie niczego nie wykonuje drugi raz; brak sektora anuluje przerwę. |
| **4. Trwałość danych Redis** | Stopniowo przenosić bany, spawn globalny, oczekujące backupy i blokady zapisów gildii do repozytoriów. Użyć indeksów, zapisów warunkowych i wersji dokumentów zamiast locków bez kontroli późnego zapisu. Krytyczne operacje wielodokumentowe rozwiązać transakcją po przejściu Mongo na replica set albo protokołem wznawialnym tam, gdzie atomowy dokument wystarcza. | Zweryfikowany import, jedna aktywna ścieżka zapisu i test odczytu starszych rekordów. |
| **5. Transfer gracza** | Przebudować `SectorManager`, `NetworkListener`, `PlayerDataListener` i zadania teleportacji na jedną maszynę stanów. Zachować InstantTransfer jako mechanizm przełączenia klienta. Chronić snapshot, cele teleportu, respawn i odzyskanie po awarii. | Bez duplikacji lub utraty ekwipunku w macierzy awarii; ręczne przejście klientem 26.3 bez regresji względem starej ścieżki. |
| **6. Końcowe przełączenie** | Osobno przełączyć kopię offline, potem publiczną sieć w uzgodnionym oknie. Legacy adapter rozliczyć kanał po kanale, z właścicielami integracji. Wyłączyć Redis dla LastPlay, gdy żaden potrzebny zapis ani konsument od niego nie zależy. | Potwierdzony rollback i zgodność danych; po restarcie cały zestaw funkcji działa na uzgodnionych backendach. |

Przy migracji zapisów: kopia i próbne odtworzenie, import do nowych
repozytoriów, porównanie liczby i treści rekordów, przełączenie jednego
właściciela zapisu, dopiero potem usunięcie starego odczytu. Przełącznik
transportu wystarcza do cofnięcia etapu komunikacji. Po migracji danych
powrót do starych JAR-ów wymaga uwzględnienia zmian zapisanych po przełączeniu
albo powrotu do spójnego punktu kontrolnego. Nie odtwarzać w ciemno starego
snapshota nad nowszym stanem gracza.

### Co przenieść z Redis dokąd

| Grupa | Docelowe rozwiązanie |
|---|---|
| Obecność, informacje o sektorze, czat, alerty i waypointy | Netty; obecność ma snapshot, zdarzenia efemeryczne nie wymagają odtwarzania historii. |
| TPA, `/tp`, `/s`, teleporty i przerwa techniczna | Celowane żądanie i jawny wynik. TPA oczekujące może wygasnąć po restarcie zgodnie z kontraktem; podjęta operacja transferu jest wznawialna. |
| Dane transferu `player:data`, cel, respawn, claim | Jeden wersjonowany rekord operacji z identyfikatorem i generacją sesji zamiast grupy niezależnych kluczy; Netty koordynuje, trwały stan pozwala odzyskać operację. Nie używać TTL jako sygnału, że operacja zakończyła się poprawnie. |
| Bany UUID/IP, ustawienia spawnu, oczekujące odtworzenia ekwipunku | Mongo jako źródło prawdy. Bany mają sprawdzane `expiresAt`; cleanup TTL może nastąpić później. Odtworzenie ekwipunku ma identyfikator i rozliczenie, z jawną ścieżką wyjaśniania niejednoznacznych wyników. |
| Profile, domy, gildie, generatory, ranking | Zachować istniejące dane i identyfikatory w Mongo. Dopasować indeksy do istniejących zapytań po ich zweryfikowaniu; cache z wersją i odczytem po starcie/reconnect. |
| `aisector:admin_chat`, `sector-border-init:*`, `invsee` | Sprawdzić konsumentów i utrzymać zgodność adapterem do czasu uzgodnienia wersji zewnętrznych. Bez zmian grantów i bez uruchamiania `/msg` ani `/reply`. |

### Krytyczny protokół transferu

1. Źródłowy Paper zamyka możliwość zmian w snapshotowanym stanie, zapisuje
   profil i utrwala snapshot ze współrzędnymi, przyczyną i sektorem
   docelowym. ACK oznacza istniejący zapis, nie samo przyjęcie pakietu.
2. Velocity zatwierdza właściwą sesję oraz trasę, cel sprawdza gotowość
   i przygotowuje lądowanie. Proxy wykonuje przełączenie przez InstantTransfer.
3. Docelowy Paper przejmuje operację warunkowo według ID i generacji. Po
   potwierdzeniu pozycji i odtworzeniu stanu zapisuje wynik. Dopiero wtedy
   zwalnia mutacje i rozlicza operację. Stare źródło nie może nadpisać celu.
4. Przy jednoznacznej odmowie przed przejęciem wraca do działania źródło.
   Przy timeoutcie po możliwym przejęciu ustalić wynik na podstawie rekordu;
   nie przywracać starego ekwipunku równocześnie na obu sektorach. Utrata
   połączenia po modyfikacji świata nie staje się automatycznie transakcją
   Mongo — obsługa granicy Paper/baza wymaga osobnego testu i reguły odzysku.

## 3. Pozostałe modernizacje

- **Java, Paper, Velocity i fork:** zacząć od Java 25 i działającego zestawu
  Minecraft 26.3. Ujednolicić docelowy build Paper API/runtime do wersji
  przetestowanej z forkiem. Aktualizować Paper, Velocity, PacketEvents i
  ViaVersion osobno od zmiany transportu. Przypiąć wersje i rewizje forków,
  budować je w CI oraz kontrolować konflikty Netty przy starcie pluginów.
- **Mongo i stare integracje SQL:** zaktualizować sterownik po testach,
  ustawić limity połączeń i kolejek, skontrolować indeksy domów, rankingów,
  gildii, generatorów i historii bloków. Stosować odczyty punktowe albo
  projekcje; najpierw sprawdzić, co spowalnia. LogBlock zachować jako osobną
  opcjonalną integrację SQL. Pozostałe ścieżki MySQL wycofać tylko po
  potwierdzeniu, że nie mają aktywnych użytkowników.
- **Ekwipunek, światy i tick:** wersjonowany snapshot oparty na obecnym
  natywnym formacie Paper. Zachować odczyt starszych backupów, migracja
  przy zapisie i porównanie realnych przedmiotów (`/ci`, stoniarki, zbroje,
  offhand, metadane). Sprawdzić koszty nasłuchów ochrony gildii i cache
  terytoriów; indeks przestrzenny lub cache sekcji wprowadzić, jeżeli ślad
  z profilera pokaże koszt. Nie przenosić operacji na świecie poza wątek
  Paper i nie zmieniać na Folia w ramach migracji transportu.
- **Build i operacje:** wersjonowany artefakt `shared` jako jedyne źródło
  wspólnych kontraktów zamiast ręcznej synchronizacji kopii; `clean verify`
  w CI dla Paper, Velocity i kontraktu transportu. Automatyczny audyt
  zależności, deklaracja wersji JAR-ów, gotowość po wczytaniu Mongo i
  rejestracji sektorów, logi z ID transferu i kontrolowany restart headless.
  Publikować źródła, patche i przykładowe konfiguracje bez danych i sekretów.

## 4. Jak zmierzyć efekt i czego pilnować

- Porównywać na tych samych sektorach, sprzęcie i wersji klienta: p50/p95
  czasu lokalnego RPC i transferu, udział zapisu Mongo i ładowania chunka,
  p95/p99 MSPT, CPU, GC, rozmiar i czas oczekiwania kolejek oraz timeouty.
  Wymaganie wydania: brak regresji w transferach i tickach, mierzalna
  poprawa czasu przetwarzania komunikatów lub mniejsze obciążenie w tej
  samej próbie. Progi liczbowe ustalić po pomiarze bazowym. Gdy dominuje
  baza lub generowanie chunków, optymalizować tę część.
- Automatycznie testować kontrakty i awarie bez klientów gry: utratę Netty,
  restart proxy lub Paper na różnych etapach, powtórzony ACK, spóźniony
  zapis, Mongo niedostępne, przepełnioną kolejkę, odbudowę cache i rollback.
  Po stronie gry użytkownik ręcznie sprawdza Spawn (gąbka i dozwolone trasy),
  granicę West/East, ekwipunek, lot, respawn, reconnect, antylogaut,
  teleporty, gildie, `/ci`, `/clear`, czat i incognito.
- Przed testami na istniejących światach potwierdzić kopie i możliwość
  przywrócenia. Kopia offline jest na `127.0.0.1:25575` i używa osobnych
  danych oraz UUID. Produkcja zachowuje Mojang i modern forwarding.
  Migrować z historią danych, OP i grantami, nie używać Redis `6379` jako
  środowiska migracji. Przy publikacji lub rollbacku nie mieszać danych
  offline i publicznych.

**Pierwszy pakiet prac:** odświeżenie mapy kanałów i kluczy, pomiar
bazowy, kontrakt `shared` oraz prototyp Netty obsługujący wyłącznie statystyki
i snapshot obecności. Porównanie ma dać podstawę do decyzji o dalszym
przenoszeniu, zanim zmieni się transfer gracza lub schemat bazy.
