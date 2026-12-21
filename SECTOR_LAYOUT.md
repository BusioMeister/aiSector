# Zamknięty spawn i mapa 1000×1000

Opcjonalny profil `src/main/resources/sectors-locked-spawn.yml`:

| Backend | X (bloki) | Z (bloki) |
|---|---|---|
| `Spawn` | 2000–2099 | 2000–2099 |
| `GameWest` | −500 do −1 | −500–499 |
| `GameEast` | 0–499 | −500–499 |

Przejście między połówkami jest na `X=0`. To jedna mapa z dwiema strefami
odpowiedzialności, nie dwie niezależnie generowane mapy. Nie ma współdzielenia
zapisu plików świata ani replikacji bloków przez plugin.

1. Zatrzymaj backendy, sprawdź kopie zapasowe światów i danych. Skopiuj **ten
   sam zapis mapy gry** do dwóch osobnych katalogów `GameWest` i `GameEast`
   (nie linkuj obu do tego samego katalogu). Zachowaj pozycje, seed i ustawienia
   generatora. Przed startem wygeneruj obszar gry i okolice granicy na obu kopiach.
2. `Spawn` otrzymuje osobny zapis świata; ustaw `/setworldspawn` wewnątrz
   jego zakresu, np. `2050 <bezpieczne Y> 2050`. Zgodność `spawn-world`
   i `game-world` oznacza zgodność nazw Bukkit na odpowiednich backendach,
   nie ten sam zapis dyskowy. Jeżeli `/spawn` i globalny respawn mają wracać
   na ten backend, ustaw też istniejącą komendą `/setspawnsector` pozycję globalną.
3. Skopiuj profil na wszystkie trzy backendy jako `plugins/aiSECTOR/sectors.yml`.
   Ustaw `this-sector-name` odpowiednio na `Spawn`, `GameWest`, `GameEast`.
4. W `velocity.toml` zarejestruj te same nazwy i ustaw `try = ["Spawn"]`.
   Uruchom **zaktualizowany** plugin Velocity z `-Daisector.locked-spawn=Spawn`
   lub `AISECTOR_LOCKED_SPAWN=Spawn`; obie konfiguracje muszą być włączone razem.
   Nie otwieraj bezpośredniego dostępu do backendów. Istniejący zapis sektora
   powracającego gracza zostaje; nowy gracz zaczyna na `Spawn`.
5. Na `Spawn` połóż suchą gąbkę (`SPONGE`) i umieść na niej dowolny przycisk.
   Przycisk musi być fizycznie zamocowany do gąbki; mokra gąbka, dźwignia
   lub przycisk zamocowany do innego bloku nie działają.

Kliknięcie losuje jedną z dwóch równych połówek. Backend docelowy sprawdza do
12 chunków (również pobliskie kolumny w obrębie wybranego chunka), poza pasem przy granicy,
i ląduje na pełnym bloku z dwoma
wolnymi blokami nad nim; woda, lawa i niebezpieczna powierzchnia są odrzucane.
Jeżeli nie znajdzie miejsca, próbuje bezpiecznego powrotu na Spawn.
Blokada spawna dotyczy ruchu, portali, teleportacji poza obszar i zmiany backendu
przez standardowe drogi proxy; publiczna komenda `/spawn` nie dostaje nowego grantu.
Wyjątki to `/tp <gracz>` i `/s <gracz>` operatora. Po sprawdzeniu OP na
Paper obsługującym komendę i zapisie danych przenoszonej postaci proxy wystawia
jednorazową zgodę na konkretny backend docelowy. Osoba przywoływana nie musi mieć OP.
Gracz może też wyjść do swojego `/home`, do domu gildii (`/g dom`, `/g baza`)
albo przez zaakceptowane `/tpa`. Obowiązują dotychczasowe uprawnienia,
sprawdzanie celu i odliczanie. Bezpośrednie `/server` pozostaje zablokowane.
Samo wgranie JAR-a nie nadpisuje istniejącego `sectors.yml` ani mapy.

Na przejściu pomiędzy sektorami gry Paper próbuje wystartować od razu przy
krawędzi docelowego sektora. Ta sama ścieżka ustawia docelową pozycję dla
`/spawn` i pozostałych transferów z konkretnym celem. Jeżeli Paper już
przyjął tę pozycję przy wejściu, przywrócenie profilu jej nie nadpisuje, nawet
gdy gracz zdążył się ruszyć. Jeśli odczyt pozycji się spóźni, zwykły transfer
nadal działa. Skrócona jest faza wczytywania, ale stockowy Velocity nadal zmienia
stan protokołu klienta przy przełączeniu — nie jest to tryb bez ekranu.

## Chunks na granicy i dalsze prace nad Velocity

Na sektorach gry klient dostaje wirtualną ścianę od 100 bloków od krawędzi;
Spawn zachowuje próg 32 bloków. Odległość renderowania w kliencie może
ograniczyć widoczność ściany, ale nie zmienia progu wysyłania.

Do 20 bloków przed najbliższą ścianą bossbar pokazuje nazwę sąsiedniego
sektora albo „Granica mapy”. Przy próbie podejścia do zewnętrznej ściany
na mniej niż 0,65 bloku gracz jest odpychany do środka i dostaje komunikat
na action barze. Wspólne krawędzie sektorów nie odpychają.
Przez pierwsze 2 sekundy po wejściu na backend nie można przekroczyć kolejnej
wspólnej krawędzi. Próba przejścia uruchamia serię impulsów ruchu
bez teleportu, z wyhamowaniem około 5 bloków od granicy lub bliżej, jeśli
przeszkoda blokuje drogę. Limit nie dotyczy ruchu wewnątrz sektora ani komend.

Do 5 bloków od krawędzi nie można postawić łódki ani do niej wsiąść.
Przekroczenie granicy łódką z graczem rozbija łódkę i odpycha graczy w głąb
bieżącego sektora. Zawartość łódki ze skrzynią wypada po stronie sektora.

## TAB i czat wejścia

Teksty pluginów znajdują się w plikach UTF-8 `plugins/aiSECTOR/messages.properties`
na każdym backendzie i `plugins/velocitysector/messages.properties` na proxy.
Każdy proces czyta swój plik. Po edycji użyj `/core reload` na dowolnym sektorze
(operator lub `aisector.core.reload`). Polecenie rozsyła żądanie przez Redis;
nie kopiuje plików i nie przeładowuje ustawień mapy ani baz danych.
Nieusunięte modyfikacje zostają w pliku przy aktualizacji, a brakujące klucze
używają domyślnych wartości z JAR-a. `{0}`, `{1}`, itd. to parametry.
MOTD serwera jest nadal ustawiane przez `/motd`.

Publiczne wiadomości wejścia i wyjścia z backendów są wyłączone. Prywatne
powitanie LastPlay.net jest wysyłane tylko przy pierwszym połączeniu z siecią.

Na 26.3 TAB ma stały układ 4 × 20, podobny do [TAB Layout](https://github.com/NEZNAMY/TAB/wiki/Feature-guide:-Layout).
Panel jest rysowany w nagłówku TAB-u, bez natywnych wierszy z główkami
i pingiem. Logowanie oraz profile graczy pozostają bez zmian.
Kolumny pokazują statystyki gracza i sektora, Top 20 graczy, Top 20 gildii
oraz informacje o gildii. Puste miejsca zachowują rozmiar panelu.
Ranga serwerowa pochodzi z głównej grupy LuckPerms (lub Operator/Gracz).
Rankingi odświeżają się w tle co około 30 sekund.

## Planowane aktualizacje

Plik `STOP` w katalogu uruchomionej sieci uruchamia globalne odliczanie
na czacie i czerwony tytuł z milisekundami, a potem zapis na trzech sektorach.
Od początku odliczania sektory zamykają GUI i blokują komendy, teleportacje,
przenoszenie przedmiotów przez lejki oraz karę za wylogowanie z walki.
Gracze mogą się poruszać w obrębie swojego sektora.
Zapis czeka na zakończenie transferów, które już trwały.
Dopiero po potwierdzeniach Velocity rozłącza
graczy z informacją o zapisaniu danych, a launcher zatrzymuje procesy.
Brak potwierdzenia anuluje planowane wyłączenie. Nie zastępuj tej procedury
samym `shutdown` na proxy.

## Cuboid i panel gildii

`/g zaloz TAG Nazwa` zajmuje cuboid o podstawie **61×61** (30 bloków w każdą
stronę od bloku środka), od dołu do góry świata. Nowe tereny nie mogą
nachodzić na inne ani przecinać granicy sektora. Środek starszej gildii
jest odczytywany z poprzedniego domu, jeśli nie ma osobnego zapisu terenu.
`/g ustawdom` zmienia wyłącznie cel teleportacji wewnątrz własnego cuboida.

`/g panel` udostępnia funkcje według rangi. Nadawanie rang wyświetla główki
członków, również offline. Lider może przyznać zarządzanie rangami, ale tylko
on może przyznać rangę Vlidera lub delegować samo zarządzanie rangami. Rozwiązanie
gildii i przekazanie przywództwa pozostają wyłącznie dla lidera. Vlider ma pozostałe uprawnienia,
Mistrz dodatkowo zaprasza, a Rekrut może stawiać i niszczyć bloki.
Lider może edytować prawa Vlidera, Mistrza i Rekruta oraz tworzyć własne rangi.
Kreator grupuje prawa w sześciu kategoriach. Y50 należy do niższego
przedziału. Strefy obsydianu są kwadratami wokół środka cuboida. Przy
specjalnych materiałach obowiązują jednocześnie ogólne prawa budowy lub
niszczenia z odpowiedniej wysokości i prawo materiału.

- Stoniarkę i obsydianarkę można stawiać także poza cuboidem.
  Wewnątrz cuboida obowiązują prawa gospodarza. Kopacz fosy, BoyFarmer
  i SandFarmer działają tylko we własnym cuboidzie.
  Złoty kilof demontuje stoniarkę; inne narzędzia korzystają z praw kopania.
  W zakładce sojuszników lider gospodarza ustawia dwa osobne prawa kopania.
- `/guildtool fosa|boy|sand` (OP) wydaje narzędzie jednorazowe. Fosa usuwa
  bloki bez dropu do pierwszej skały macierzystej, pojemnika, generatora lub
  bloku, na którego zniszczenie gracz nie ma uprawnień. Farmery analogicznie
  wypełniają wolną przestrzeń pod sobą obsydianem lub piaskiem.
- `[LOCK]` umieszcza się w pierwszej linii tabliczki na boku lub na skrzynce.
  Własną tabliczkę może zdjąć właściciel lub lider gospodarza.
- `/ghistoria` pokazuje historię wskazanego bloku, a `/ghistoria x y z`
  również historię miejsca po zniszczonym bloku. Jeżeli świat jest obsługiwany
  przez LogBlock, komenda czyta LogBlock; bez niego aiSector zapisuje i
  pokazuje podstawową historię stawiania i kopania we własnym cuboidzie.
- `/ppa` rozsyła członkom gildii punkt pomocy ważny 60 s. Na pasku jest sektor
  i pozycja, a w docelowym świecie także kierunek i odległość. Kliknięcie
  wiadomości kopiuje współrzędne.
- `/g magazyn ustaw` i `/g zbiorka ustaw` oznaczają wskazaną pustą beczkę
  we własnym cuboidzie. Wpłacać mogą członkowie, odbiór wymaga osobnego
  prawa dla magazynu lub zbiórki. Aby zdjąć oznaczenie, opróżnij i zamknij
  beczkę, po czym użyj odpowiedniej komendy z `zamknij`.
- `/incognito` maskuje nick i gildię w czacie aiSector i nad postacią.
  Profil Minecraft i lista TAB nadal używają prawdziwego nicku.
- Regeneracja jest oznaczona jako „W planach”.

### Opcjonalna konfiguracja LogBlock

LogBlock [build 236](https://www.iani.de/jenkins/job/LogBlock/236/artifact/target/LogBlock.jar) deklaruje
obsługę API 26.3. Umieść `LogBlock.jar` w `plugins/` sektorów ze śledzonymi
światami. Skonfiguruj dedykowany schemat i konto SQL dla każdego sektora
i oddzielne schematy i konta dla kopii offline, ponieważ nazwy światów mogą
się powtarzać między procesami. Przykładowe klucze w `plugins/LogBlock/config.yml`:

```yaml
loggedWorlds:
  - world
mysql:
  protocol: mysql
  host: 127.0.0.1
  port: 3306
  database: lastplay_offline_gameeast_logblock
  user: lastplay_offline_east
  password: "<lokalne hasło>"
  useSSL: true
  requireSSL: true
```

Podmień `world` na rzeczywistą nazwę świata. `/lb` to osobna komenda
administracyjna LogBlock. Prawa odczytu gildii sprawdza `/ghistoria`; zwykłym
graczom nie przyznawaj globalnych uprawnień LogBlock. Rollback nie jest
częścią panelu gildii.

FAWE 2.16.3 (zamiast WorldEdit) jest dodatkiem Paper na wszystkich sektorach.
Uprawnienia cuboidów gildii egzekwuje aiSector na podstawie danych z MongoDB.
Tworzenie cuboida domyślnie nie wkleja schematu ani nie modyfikuje bloków.

## Punkty PvP

Udane trafienie PvP włącza antylogaut na 20 sekund dla obu stron.
Rozłączenie przed końcem powoduje śmierć; zwykły restart backendu
nie nalicza kary. Odliczanie z trzema miejscami po przecinku jest wyświetlane
nad paskiem przedmiotów i aktualizowane raz na tick. Podczas walki crafting
i zmiana sektora są zablokowane. `combat.blocked-commands: ["*"]` domyślnie
wyłącza wszystkie komendy. Zamiast `*` można podać listę prefiksów, np.
`["spawn", "g dom", "g baza", "home", "sethome", "ec", "enderchest"]`
(uwzględnij aliasy komend). Edytuj ten klucz w `plugins/aiSECTOR/config.yml`;
`/core reload` przeładowuje teksty, a nie reguły `config.yml`.

Administrator z `aisector.astats` może przełączyć własne obejście przez
`/astats bypasscommand` albo ustawić je jawnie: `/astats bypasscommand on|off`.
`/astats bypasscommand <nick> on|off` robi to dla gracza na tym samym sektorze.
Ustawienie zapisuje się w profilu i przechodzi między sektorami. Obejście
wyłącza blokady i karę za rozłączenie, ale nie zmienia zasad zwykłej śmierci
ani zabezpieczenia ekwipunku w trakcie transferu. Sama komenda zarządzania
pozostaje dostępna w walce.

Każdy profil zaczyna od 1000 pkt. Przy równym rankingu wygrana daje
30 pkt, a porażka odbiera 32 pkt. Maksima to +49 i −50. Gdy zwycięzca
ma co najmniej 300 pkt przewagi albo ofiara ma najwyżej 1 pkt, ranking
nie zmienia się. Jeśli punkty się zmieniają, strata ofiary jest większa
niż zysk zabójcy. Cooldown przeciw tej samej osobie nie jest jeszcze aktywny.
Zabójstwo członka innej gildii dodaje do rankingu gildii zabójcy tyle, ile
otrzymał zabójca. Śmierć od środowiska zeruje serię, ale nie odbiera punktów.

`/astats <nick>` pokazuje statystyki. Operator może użyć np.
`/astats <nick> add ranking 30` lub `/astats <nick> set killstreak 5`.
Edycja wymaga wczytanego profilu na tym samym sektorze.

W `/backup <nick>` zwykły LPM oddaje tylko ekwipunek. Shift + LPM
zwraca również stratę punktów zapisaną dla tego zgonu i odejmuje jedną śmierć.
Gracz musi być na sektorze administratora; stare backupy nie mają danych
do zwrotu. Nie cofamy punktów zabójcy ani jego gildii.


Na każdym backendzie gry Paper utrzymuje po jednym rzędzie chunków po obu
stronach wspólnej granicy (128 na backend w tym układzie). Ładuje je
asynchronicznie po starcie i zwalnia własne bilety przy wyłączeniu. Spawn nie
ładuje granicy pomiędzy sektorami gry. Log `Seam chunk tickets ready` pokazuje
faktyczną liczbę przypiętych chunków. Nie jest to ładowanie całej mapy.

W Velocity 4.3.1 `LoginSessionHandler.handle(ServerLoginSuccessPacket)` uruchamia
`ClientPlaySessionHandler.doSwitch()` dla już zalogowanego gracza. Samo
podgrzanie chunków nie pomija tej rekonfiguracji. Eksperymentalna ścieżka
proxy musi najpierw osobno przygotować docelowy backend i porównać stan
konfiguracji klienta (wersję, registry, tagi, znane pakiety i paczki zasobów).
Zmianę bez rekonfiguracji można dopuścić tylko na zgodnych parach backendów;
przy różnicy stanu lub błędzie potrzebna jest standardowa ścieżka Velocity.
Lokalna instancja używa opcjonalnego [forka Velocity](https://github.com/BusioMeister/VelocityPlugin/blob/master/SEAMLESS_FORK.md)
z ręcznie zatwierdzonymi trasami dla tego układu. Nie jest to automatyczne
porównanie rejestrów. Akcja `trace-seam` agenta lokalnego smoke
zapisuje faktyczne zmiany ekranów w oficjalnym kliencie do porównania z prototypem.

Pomiar lokalny z przypiętymi chunkami, po jednym przejściu `GameEast → GameWest`:
`PLAY 0 ms → ServerReconfigScreen 201 ms → LevelLoadingScreen 709 ms → PLAY 1109 ms`.
To pomiar pojedynczej próby, nie średnia ani porównanie A/B. Pierwszy ekran
wynika z rekonfiguracji używanej przez Velocity; drugi z ponownego
załadowania poziomu przez klienta. Pominięcie samej rekonfiguracji nie jest
wystarczającym kryterium dla trybu bez ekranu. Test prototypu musi potwierdzić
brak **obu** ekranów oraz poprawną wymianę chunków, bytów, inventory, pozycji i
bordera; nie wolno uznać trzymania starego obrazu bez synchronizacji stanu za sukces.

## Lot podczas transferu

Wraz z trybem gry przenosimy informację, czy gracz rzeczywiście leciał.
Docelowy Paper zezwala na lot na podstawie trybu gry albo uprawnienia
zapisanego przez `/fly`, a nie samej flagi aktywnego lotu. Wyłączenie
`/fly` nie odbiera graczom w Creative możliwości latania. Przycisk w
typowym przypadku przygotowuje bezpieczne lądowanie jeszcze przed
pierwszym pakietem pozycji; gdy nie da się tego zrobić w limicie czasu,
pozostaje dotychczasowe wyszukiwanie po wejściu.

## Gotowa mapa od zera

Archiwum mapy, jeśli zostało wygenerowane lokalnym narzędziem
`tools/runtime/package_layout_worlds.py`, zawiera osobne katalogi
`Spawn/world`, `GameWest/world`, `GameEast/world` oraz `sectors.yml`.
`GameWest` i `GameEast` są kopiami tego samego zapisu wygenerowanego przed
podziałem. W `Spawn/world` przygotowano platformę i przycisk na gąbce przy
`2050 127 2046`. Rozpakuj każdy świat tylko do odpowiedniego, zatrzymanego
backendu, po sprawdzeniu backupu. Nie nadpisuj istniejących `world/` w ciemno.
## Netty: statystyki i lista graczy

Velocity i Paper czytają `sector-netty.properties` z katalogu danych
własnego pluginu. Brak pliku oznacza `mode=redis`. W `mode=shadow` stara
ścieżka pozostaje źródłem dla graczy, a Velocity porównuje statystyki i
listy graczy z Netty na poziomie `DEBUG`. W `mode=netty` te dwa obszary
korzystają wyłącznie z Netty. Ustaw ten sam tryb na proxy i wszystkich
sektorach przy zatrzymanej kopii offline. Tryb `netty` przełącza także GUI
sektorów, wyszukiwanie aktywnego UUID, pogodę, czas, `/core reload`,
komunikaty śmierci, `/ppa`, `/kick`, `/alert`, invalidacje gildii, sterowanie przerwą i potwierdzenia
bezpiecznego zatrzymania. Transport potwierdza rozesłanie zwykłych zdarzeń;
przerwa zapisu wymaga odrębnych potwierdzeń sektorów.
Polecenie przełączenia sektora (przejście granicy i trasy ze Spawnu) idzie
przez Netty. Wszystkie sektory i proxy muszą mieć zgodny tryb i wersję
pluginów. Żądanie zapisu od Velocity, odpowiedź sektora i powiadomienie
o anulowaniu też idą przez Netty. Snapshot transferu, rezerwacja,
warunkowe sprzątanie przy anulowaniu i nieprzeniesione usługi nadal
wymagają Redis.
Przy `/tpa` i `/tpaccept` żądanie oraz celowane zlecenie rozgrzewki
także idą przez Netty; przejście na inny sektor nadal pobiera snapshot
ze starej ścieżki. Zdalne `/tp` odczytuje pozycję z właściwego sektora
przez jednorazowe żądanie Netty. `/s` i `/send` przyjmują żądania po
Netty; rezerwacja celu i zapis w teleportach administracyjnych nadal
korzystają z Redis.
W trybie `netty` ukrycie aktywnych graczy jest odtwarzane z list
przesyłanych przez przypisane sektory. Flaga `/v` pozostaje w profilu
Mongo, a zewnętrzny `aisector:admin_chat` nadal działa po staremu.
Tagi gildii w `netty` są nakładane na lokalnej tablicy wyników gracza,
bez wysyłania pakietu przez Redis do własnego sektora.

Przykład dla Velocity:

```properties
mode=shadow
host=127.0.0.1
port=25675
certificate=tls/proxy.pem
private-key=tls/proxy-key.pem
trusted-ca=tls/offline-ca.pem
sector.Spawn=tls/spawn.pem
sector.GameWest=tls/gamewest.pem
sector.GameEast=tls/gameeast.pem
```

Przykład dla Paper GameEast:

```properties
mode=shadow
host=127.0.0.1
port=25675
certificate=tls/gameeast.pem
private-key=tls/gameeast-key.pem
trusted-ca=tls/offline-ca.pem
```

Ścieżki są względem katalogu danych pluginu. Certyfikat proxy musi mieć
SAN zgodny z `host` klienta. Każdy backend ma osobny certyfikat, dokładnie
ten, który wprowadzono w `sector.<nazwa>` na proxy. Klucze prywatne w PEM
(PKCS#8) są tylko na właściwym procesie; offline i publiczna sieć używają
oddzielnych certyfikatów. Przełączenie na `redis` cofa wybór transportu
komunikacji po restarcie. To nie cofa ewentualnego przełączenia baz.

### Ustawienia trwałe w Mongo przy testowym przełączeniu

- Na wszystkich sektorach `global-spawn.storage: mongo`. Do
  `global-spawn.bootstrap-json` wpisz wcześniej odczytany i sprawdzony JSON
  spawnu; może zostać wstawiony tylko przy braku rekordu. Każdy sektor ma
  mieć to samo źródło zapisu.
- `private-messages.storage: mongo` na wszystkich sektorach korzysta z
  `private_message_preferences`. Dokumenty mają `_id` z UUID i pola
  `disabled` oraz opcjonalne `legacyBypass`. `/msg` i `/reply` nadal
  nie są włączane. Przed przełączeniem istniejącej sieci przenieś wartości
  `pm_disabled:*` i `bypass_pm:*` z autoryzowanej kopii.
- `moderation.storage: mongo` na wszystkich sektorach i
  `-Daisector.moderation.mongo=true` w Velocity włączają repozytorium
  `network_bans` oraz powiadomienia po Netty. Do czasu migracji istniejących
  banów pozostaw domyślną konfigurację. Kontrola wejścia nadal sprząta
  snapshot transferowy w Redis w osobnej operacji.
- `-Daisector.maintenance.mongo=true` w Velocity używa dokumentu
  `network_settings/_id=maintenance-access` z polami `enabled` i `entries`
  (UUID whitelisty). Przenieś istniejący stan i whitelistę przed
  przełączeniem. Redis `maintenance_prepare` pozostaje w starym trybie;
  w źródłach LastPlay nie ma jego konsumenta.
- `backups.pending-storage: mongo` na wszystkich sektorach kolejkuje
  odbiór ekwipunku w dokumencie `death_backups`. Przełączaj, gdy stara
  kolejka `player:pending_backup:*` została rozliczona lub przeniesiona.
  Układ nie nadpisuje starej kolejki. Przy niejednoznacznym przerwaniu
  aplikacji rekord zachowuje pole `restore_consumer` do ręcznego
  rozliczenia; kolejny login nie odtwarza go automatycznie.
- `guilds.lock-storage: mongo` włącza Mongo zamiast Redis do blokowania
  tworzenia terytorium, zmian gildii i przypisania członków. Przełącz
  wszystkie Paper razem, gdy są zatrzymane. Blokada trzymana po awarii
  nie wygasa automatycznie: w `guild_write_locks` pozostają klucz, właściciel
  i czas uzyskania. Nie zwalniaj blokady, dopóki jej właściciel może
  jeszcze zapisać dane.

### Trwałe transfery i kopia offline bez Redis

Przy zatrzymanej kopii offline ustaw na **wszystkich Paper**
`sector-transfers.mongo-seams: true` i `backups.pending-storage: mongo`,
a na Velocity `-Daisector.transfer.mongo-seams=true` i
`-Daisector.locked-spawn=Spawn`. Wszystkie pluginy muszą używać aktualnej
wersji i trybu `netty`. Przed zmianą opróżnij lub przenieś starą kolejkę
backupów; domyślne konfiguracje niczego nie przełączają. Wersję proxy
i wersje Paper zmieniaj razem: nowa telemetria rozróżnia obsługę samej
granicy od obsługi wszystkich tras.

Magazyn `sector_transfers` obejmuje granicę GameWest–GameEast, respawn,
przycisk wyjścia ze Spawnu, przejścia po odliczaniu i międzysektorowe
teleporty administracyjne. Przy wznowieniu Velocity wybiera
docelowy sektor aktywnego przejścia. Jeśli Paper nie potwierdzi zapisu
identyfikatorem operacji w aktualnym pliku gracza, snapshot zostaje w
Mongo i gracz nie dostaje go drugi raz. Przed wyłączeniem opcji trzeba
rozliczyć wszystkie operacje `ROUTING` i `CLAIMED`.

`LASTPLAY.cmd` włącza ten zestaw w oddzielnej kopii opisanej
w [WORKSPACE.md](WORKSPACE.md). Pluginy mają wtedy `redis.enabled: false`
(Paper) i `-Daisector.redis.enabled=false` (Velocity), a ustawienia
spawnu, administracja, przerwa, PM, backupy i blokady gildii używają
MongoDB. Tryb zgodności Redis nadal jest dostępny dla starszych instalacji.

W trybie bez Redis bezpośrednia zmiana backendu jest blokowana również
na sektorach gry. Należy używać przejść i komend obsługiwanych przez
Paper. Po awarii proxy o sektorze ponownego wejścia decyduje ostatnia
operacja Mongo, także gdy zakończono ją przed zapisem preferencji w proxy.

### Próba importu danych Redis na kopiach

Zatrzymaj sektory i proxy obsługujące kopie, zachowaj kopie baz i uruchom
instancje Redis oraz MongoDB tylko na `127.0.0.1`, na osobnych portach
co najmniej `30000`. Użyj danych jednego środowiska; UUID offline nie
są odpowiednikami UUID kont Mojang. Przykład z katalogu workspace:

```powershell
.\mvnw.cmd -B -ntp -DskipTests package
java -cp aiSector/target/aiSector-2.0.0-SNAPSHOT.jar tools/runtime/ImportLastPlayRedis.java --preview 36381 37027 lastplay_migration_rehearsal
```

Jeśli Redis kopii jest chroniony, hasło przekazuje
`LASTPLAY_MIGRATION_REDIS_PASSWORD`. Po sprawdzeniu podsumowania można
użyć `--apply` **na tej samej kopii**. Narzędzie przenosi globalny
spawn, whitelistę ze stanem przerwy, preferencje PM oraz aktywne bany.
Zapisuje wyłącznie brakujące rekordy; ponowienie rozpoznaje wpisy już
przeniesione. Konflikt w Mongo lub aktywna kolejka snapshotów/backupów
blokuje import. Skopiowane światy i baza Mongo są osobnym wejściem
próby; importer nie przenosi ich ani nie zapisuje nic do Redis.

### Rozliczenie transferu na zatrzymanej kopii

Zatrzymaj proxy i wszystkie sektory kopii. Uruchom wyłącznie jej Mongo
na dedykowanym porcie jak w próbie importu. Raport pokazuje niezakończone
transfery, oczekujące backupy i blokady gildii, bez zawartości ekwipunku
ani tokenów blokad:

```powershell
java -cp aiSector/target/aiSector-2.0.0-SNAPSHOT.jar tools/runtime/InspectLastPlayRecovery.java --report 37027 lastplay_migration_rehearsal
```

`ROUTING` sam wznawia się przy wejściu na sektor docelowy. `CLAIMED` z
potwierdzeniem w aktualnym zapisie Paper może zostać domknięty bez
ponownego zastosowania snapshotu. Przykład (podstaw dokładnego gracza
i operację z raportu, a `world` to główny świat sektora):

```powershell
java -cp aiSector/target/aiSector-2.0.0-SNAPSHOT.jar tools/runtime/InspectLastPlayRecovery.java --complete-saved-transfer 37027 lastplay_migration_rehearsal D:\kopia-lastplay world UUID_GRACZA UUID_OPERACJI
```

Brak potwierdzenia oznacza, że nie wiadomo, czy ekwipunek został
zastosowany. Narzędzie odmawia zapisu w takim przypadku. Odbiór backupu
po awarii Paper potwierdza automatycznie przy kolejnym wejściu, ale tylko
jeżeli odczyta z pliku gracza znacznik tego backupu i tego samego odbioru.
Starszy lub niepotwierdzony odbiór oraz blokada gildii pozostają do
sprawdzenia; raport ich nie modyfikuje.
