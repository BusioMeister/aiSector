# aiSector

**Start od zera:** [instrukcja wdrożenia trzech sektorów i własnego silnika](deploy/README.md).

Opcjonalny układ zamkniętego spawna i dwóch sektorów jednej mapy: [SECTOR_LAYOUT.md](SECTOR_LAYOUT.md).

**Kod obu pluginów i instrukcja przeglądu:** [WORKSPACE.md](../WORKSPACE.md). Kod proxy jest w [`VelocityPlugin/`](../VelocityPlugin/).

## Rewrite 2.0 — 2026-11-02

Paper 26.3, Java **25**. Zgodny moduł proxy: [VelocityPlugin](https://github.com/BusioMeister/VelocityPlugin).

Budowanie w głównym katalogu repozytorium:

```powershell
.\mvnw.cmd -B -ntp -pl aiSector -am clean verify
```

Linux/macOS: `sh ./mvnw -B -ntp -pl aiSector -am clean verify`. Wynik: `aiSector/target/aiSector-2.0.0-SNAPSHOT.jar`.

Konfiguracja backendu: `src/main/resources/config.yml` to szablon bez sekretów. Skonfiguruj nazwę sektora, MongoDB, Netty/mTLS i forwarding. MySQL domyślnie wyłączony. `/spawn` publiczny, `/msg` i `/reply` nieaktywne; lokalny edytowalny invsee zachowany. [Konfiguracja układu sektorów](SECTOR_LAYOUT.md).

## Oryginalny opis projektu

Zaawansowany plugin sektorowy dla serwerów Minecraft
Witaj w repozytorium projektu aiSector! Jest to kompleksowy system zaprojektowany do zarządzania siecią połączonych serwerów Minecraft (sektorów), stworzony z myślą o płynnej i zintegrowanej rozgrywce na dużą skalę.

O Projekcie i Autorze
Co wyróżnia ten projekt? Został on stworzony przez pasjonata, który na co dzień nie ma wiele wspólnego z profesjonalnym programowaniem. To podróż i eksperyment, mający na celu sprawdzenie, jak potężne i skomplikowane narzędzia można zbudować, korzystając z nowoczesnych technologii.

Prawie 99% kodu w tym repozytorium zostało wygenerowane przy pomocy zaawansowanych modeli sztucznej inteligencji, takich jak Gemini 2.5 Pro oraz ChatGPT 4.0 i 5.0.(Nawet to co teraz czytsz) Cały proces polegał na iteracyjnym zadawaniu pytań, opisywaniu problemów i wspólnym debugowaniu z AI, co doprowadziło do powstania tego w pełni funkcjonalnego pluginu.

Projekt jest w pełni darmowy i udostępniony jako open-source. Będę niezwykle szczęśliwy, jeśli zdecydujesz się go użyć, przetestować lub nawet rozwinąć. Każda opinia i wkład są dla mnie niezwykle cenne!
