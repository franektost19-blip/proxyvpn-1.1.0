ProxyVPN 1.1.0 - Fabric 1.21.4 (klient, Java 21)

CO ROBI
  Cały ruch gry (wejście na serwer ORAZ ping listy serwerów) idzie przez proxy SOCKS5 (z loginem/hasłem lub bez).
  Ustawienie jest czytane przy KAŻDYM nowym połączeniu - zmiana IP działa od razu, bez restartu gry.
  Gdy VPN jest włączony, a proxy nie działa, połączenie SIĘ NIE UDAJE (nigdy nie łączy po cichu z Twojego prawdziwego IP).
  Potrzebujesz działającego serwera proxy SOCKS5 (adres:port) - mod nie "tworzy" IP.

JAK UŻYWAĆ
  Panel:   R-Shift w grze, przycisk "VPN" na liście serwerów (Multiplayer) albo /vpn gui
  Karty:   Proxy (IP, port, login, hasło, włącz/wyłącz, Testuj, Sprawdź IP, Rozłącz i połącz ponownie)
           Historia (użyte proxy, kliknij żeby wczytać) / Informacje (status + ostatnie połączenia) / Ustawienia
  Powiadomienia: udane/nieudane połączenie w prawym dolnym rogu.
  Komendy: /vpn set 1.2.3.4:1080 [login hasło] | /vpn on | /vpn off | /vpn status | /vpn test | /vpn ip | /vpn gui
  Zmiana IP: wpisz nowy adres -> Zapisz -> kliknij serwer na liście. Będąc już na serwerze: "Rozłącz i połącz ponownie".

BUDOWANIE
  Najłatwiej przez GitHub: wrzuć cały folder (razem z .github) do nowego repozytorium -> Actions -> "build"
  -> Artifacts -> proxyvpn-jar -> proxyvpn-1.1.0.jar.
  Lokalnie (Java 21):  gradle wrapper --gradle-version 8.12 ; ./gradlew build   (jar: build/libs/proxyvpn-1.1.0.jar)
  Testy rdzenia (bez Minecrafta):  patrz .github/workflows/build.yml (javac ... tests/SelfTest.java)

INSTALACJA
  Do folderu .minecraft/mods wrzuć proxyvpn-1.1.0.jar oraz Fabric API 0.119.2+1.21.4 (Fabric Loader 0.16+).

UWAGI
  - Config: .minecraft/config/proxyvpn.properties - zawiera hasło proxy jawnym tekstem, nie udostępniaj go.
  - Hasło nie trafia do logów ani do historii.
  - Logowanie do konta Minecraft (Mojang/Microsoft) nie idzie przez proxy - tylko połączenia z serwerami gry.
  - Nazwa serwera jest wysyłana do proxy (DNS po stronie proxy), ale sam Minecraft wciąż robi lokalne zapytanie DNS/SRV.
