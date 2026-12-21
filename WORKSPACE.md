# Pełny kod workspace

Plugin Paper i jego testy są w `src/`. Plugin proxy i jego testy:
[BusioMeister/VelocityPlugin](https://github.com/BusioMeister/VelocityPlugin).
Wspólne źródła, wszystkie narzędzia audytu/runtime, nadrzędny Maven reactor i pełne
checkpointy rewrite znajdują się w **`workspace/`**. `build-support/` nadal pozwala
budować każdy plugin osobno.

## Odtworzenie pełnego układu

Wymagane: Git, Python 3.11+, JDK 25; Maven pobierany przez dołączony wrapper.
W pustym katalogu nadrzędnym:

```shell
git clone https://github.com/BusioMeister/aiSector.git aiSector
git clone https://github.com/BusioMeister/VelocityPlugin.git VelocityPlugin
python aiSector/workspace/tools/restore_workspace.py .
```

Następnie `sh ./mvnw clean verify` (Windows: `.\mvnw.cmd clean verify`).
Restore sprawdza manifest SHA-256 z normalizacją CRLF/LF i **nie nadpisuje**
istniejących różniących się plików ani katalogów repozytoriów. Kopiuje parent,
shared, tools i dokumentację do katalogu nadrzędnego dwóch klonów.

## Próba ręczna migracji Netty/Mongo na Windows

Do przeglądu gotowej migracji pobierz gałąź `netty-migration` z obu repozytoriów
(`git clone --branch netty-migration …`) przed odtworzeniem workspace.
Następnie uruchom w katalogu nadrzędnym:

```powershell
.\LASTPLAY.cmd
```

Launcher używa oddzielnej kopii w `run/lastplay-no-redis`. Uruchom
„Uruchom wszystko” w panelu. Kopia używa MongoDB i Netty bez Redis i WSL.
Minecraft Java **26.3**: `127.0.0.1:25575`, panel:
`http://127.0.0.1:8787`. Na tych samych portach może pracować tylko jedna
kopia. Szczegóły wymagań są w odtworzonym `README.md`.

JAR-y nie zawierają Jedis ani trybu zgodności. `/invsee` pozostaje lokalne
i edytowalne; dawne zewnętrzne subskrypcje nie są częścią wydania. Papier
ustawia border przy wejściu własnym mechanizmem, a proxy blokuje bezpośrednie
zmiany backendu. Ten przegląd gry jest etapem przed wdrożeniem, niezależnym
od ukończenia usuwania zależności w kodzie.

1. `/sectorinfo`: trzy sektory online, każdy pokazuje TPS i RAM.
   Na Spawnie sprawdź, że `/server GameEast` jest zablokowane, po czym
   wyjdź przyciskiem na gąbce. Na GameWest sprawdź ponownie, że
   `/server GameEast` jest zablokowane i normalna granica nadal działa.
2. Na sektorze gry daj sobie przedmiot i zbroję, wybierz wyraźnie inny
   slot, włącz `/fly`, unieś się i podejdź do granicy. `/tppos -2 141 0`
   ustawia po zachodniej stronie granicy. Przejdź przez `X=0` i wróć
   po upływie blokady przejścia. `/sektor <TwójNick>` powinien za każdym
   razem pokazać właściwy sektor; ekwipunek, zbroja, XP, aktywny slot i
   lot mają się zachować.
3. Z drugim graczem sprawdź `/tpa <nick>` i `/tpaccept` (raz na tym
   samym, raz na różnych sektorach). Na różnych sektorach wykonaj też
   `/tp <nick>`, `/s <nick>` oraz `/send <nick> GameEast` (gdy jest na
   GameWest). Pierwsze dwie komendy kierują do gracza, ostatnia do punktu
   wejścia sektora. Sprawdź ekwipunek, XP i aktywny slot po każdej próbie.
   `/alert test` ma dotrzeć do każdego dokładnie raz.
4. Sprawdź `/spawn` z GameWest lub GameEast. Zgiń na sektorze gry i
   naciśnij „Odrodzenie”: gracz ma trafić na ustawiony spawn z ekwipunkiem
   po śmierci, bez przedmiotów pozostałych po dawnej wizycie na Spawnie.
   Zamknij i ponownie otwórz połączenie po normalnym przejściu granicy:
   ma wczytać się właściwy sektor i stan gracza.
5. Zatrzymaj całość przyciskiem „Wyłącz wszystko z zapisem”. W
   `run/lastplay-no-redis/Proxy.log` oczekiwany jest `SAFE_SHUTDOWN_READY`.
   Po ponownym starcie sprawdź zapisany stan.

## Zakres publikacji

- Pełne źródła obu pluginów i shared, unit tests, wrapper i POM-y.
- Narzędzia sprawdzania permissions/parity oraz źródła klientowego smoke harness.
- Dokumentacja protokołów, plan, backlog, status i raport release.
- Nie dołączono światów, baz/Redis dumpów, prywatnych sekretów, caches, środowiska
  `.minecraft`, runtime logów, kompilatów ani lokalnego checkoutu upstream Purpur.

Narzędzia runtime dokumentują poprzedni lokalny staging Windows. Publikacja ich
źródeł **nie uruchamia** serwerów i nie konfiguruje środowiska automatycznie.
Przed jakimkolwiek smoke sprawdź ścieżki, endpointy, wersje, wymagane serwery
oraz zweryfikowane backupy; nie kieruj testów na produkcję.
Checkpointy i lokalne ścieżki z listopada 2026 są historycznymi dowodami,
nie zawartością załączoną do repozytorium ani deklaracją nowych testów runtime.

## Weryfikacja pełnego eksportu — 2026-11-11

Odtworzono wszystkie 50 plików nadrzędnego workspace z manifestu do izolowanego
katalogu z kopiami źródeł obu pluginów. Pełne `clean verify` zakończyło się
`BUILD SUCCESS` (122 testy Maven). Audytory/klient i nowy restore mają łącznie
12 zaliczonych testów Python. W tej publikacji nie powtarzano runtime smoke
ani nie uruchamiano środowiska produkcyjnego.
