# simply-tv

Aplikacja na Android TV dla [simply-dvb](../simple-dvbt) (działa też z tvheadend). Dodaje serwer
DVB jako **źródło we wbudowanej aplikacji TV telewizora** (Android TV Input Framework): kanały z
logotypami i program TV pojawiają się na liście kanałów i w przewodniku telewizora, a obraz
odtwarza odtwarzacz telewizora ze sprzętowym dekodowaniem (HEVC, AC-3/E-AC-3, MPEG-2…).

* **Protokół**: HTSP tvheadend (port 9982) – kanały, EPG, nagrania i bilety (ticket); strumienie
  po HTTP (port 9981, `/stream/channelid/<id>`), dokładnie jak klienci tvheadend.
* **Kanały i logotypy**: zapisywane w bazie TV Androida (`TvContract`), logotypy z serwera
  (`/imagecache/<id>`) – bez płatnych pakietów.
* **Program TV**: 7 dni, gatunki, opisy; odświeżany co godzinę i na żądanie.
* **Nagrywanie**: na serwerze (DVR simply-dvb). Z aplikacji (*Program TV i nagrywanie*, OK na
  audycji) oraz – jeśli aplikacja TV telewizora to obsługuje – z jej przewodnika. Gotowe nagrania
  są w aplikacji (*Nagrania*: odtwórz, zatrzymaj, usuń) i na liście nagrań telewizora.
* **Odtwarzanie**: ExoPlayer (Media3) na powierzchni aplikacji TV; wybór ścieżki dźwiękowej i
  napisów DVB z menu telewizora; nagrania z przewijaniem.
* **Własny odtwarzacz** (*Odtwarzacz simply-tv*): pełny ekran, kanał +/− i numery z pilota, OK = lista kanałów z logotypami i bieżącą audycją, pasek informacji z „teraz/następnie”. Działa niezależnie od aplikacji TV – można używać obu.
* Języki: angielski, polski (wg języka telewizora).

Docelowo: Android TV 8.0+ (testowy cel: Sony BRAVIA z Android TV 12).

## Budowanie

Potrzebny jest tylko Docker:

```sh
scripts/build-apk.sh            # -> dist/simply-tv-<wersja>.apk
```

Pierwsze budowanie tworzy obraz budujący (JDK 17 + Android SDK, ok. 1,5 GB) oraz klucz podpisu w
`keystore/`. **Zachowaj katalog `keystore/`** (zrób kopię): Android instaluje aktualizację tylko
wtedy, gdy jest podpisana tym samym kluczem.

## Instalacja na telewizorze

1. TV: *Ustawienia → System → Informacje* – naciśnij 7× *Kompilacja* (tryb dewelopera).
2. TV: *Ustawienia → System → Opcje programisty* – włącz *Debugowanie przez sieć* (*Debugowanie ADB*).
3. Komputer (ta sama sieć):

   ```sh
   scripts/install-tv.sh <adres TV>      # np. 192.168.1.50
   ```

   Za pierwszym razem telewizor zapyta, czy zezwolić temu komputerowi – wybierz *Zawsze zezwalaj*
   i uruchom polecenie ponownie, jeśli się zatrzymało.

## Parowanie kodem QR

Na ekranie konfiguracji wpisz tylko adres serwera i wybierz **Paruj kodem QR**. Zeskanuj kod telefonem, zaloguj się do panelu simply-dvb i zatwierdź – telewizor dostaje własny token dostępu, nic nie trzeba wpisywać pilotem (albo wpisz 6-znakowy kod w panelu: *Dostęp → Sparuj telewizor*).

## Kilka serwerów

simply-tv trzyma listę serwerów (*Serwery* na ekranie startowym, otwiera się też z „konfiguracji kanałów” w aplikacji TV). Dla każdego serwera:

* **Używaj w odtwarzaczu** – serwer aktywny dla własnego odtwarzacza, przewodnika i nagrań. W odtwarzaczu otwórz listę kanałów (OK) i wciśnij **w lewo**, aby przełączyć serwer; ostatni kanał jest pamiętany osobno dla każdego serwera.
* **Źródło aplikacji TV wł./wył.** – czy kanały tego serwera trafiają do wbudowanej aplikacji TV telewizora. Kilka serwerów może zasilać ją jednocześnie; nazwa serwera widnieje jako sieć kanału. Wyłączenie serwera usuwa jego kanały (i nagrania) z aplikacji TV przy następnej synchronizacji.
* **Wczytaj kanały do aplikacji TV** od razu synchronizuje wszystkie włączone serwery.

## Przejście z wersji 0.8 i starszych (`io.simplydvb.tv`)

Od 0.9 identyfikator aplikacji to `io.simplytv`, więc Android instaluje ją jako nową aplikację obok starej. Po instalacji: dodaj serwer ponownie (parowanie kodem QR), w razie potrzeby włącz ponownie autostart, skonfiguruj kanały w aplikacji TV (wejście jest nowe), a potem odinstaluj starą: `adb uninstall io.simplydvb.tv`.

## Ekran startowy

Najpierw odtwarzacz: *Oglądaj telewizję* ma fokus, więc OK otwiera go na ostatnim kanale. Pod tytułem widać ten kanał i to, co na nim teraz leci, z paskiem postępu – dane z serwera (`/api/epg/events/grid`), odświeżane po zakończeniu audycji. Niżej: Program TV, Nagrania, Aplikacja TV (wbudowana aplikacja telewizora z kanałami simply-tv) i Ustawienia (tam jest zarządzanie serwerami). Dalej lista serwerów – zielona kropka: serwer odpowiada, czerwona: niedostępny (sprawdzane co minutę), z adresem, wersją i tym, co przyniosła ostatnia synchronizacja; OK na serwerze ustawia go jako aktywny, Synchronizuj odświeża wszystkie. Na dole klawisze pilota w odtwarzaczu.

## Informacje na ekranie (OSD)

Przy każdej zmianie kanału, a przyciskiem INFO lub strzałką w lewo w dowolnej chwili, odtwarzacz pokazuje na dole: numer, logo i nazwę kanału; małe znaczniki z obrazem (Full HD 1920×1080 50 fps), dźwiękiem (E-AC-3 5.1), sygnałem i SNR z serwera (zielony / pomarańczowy / czerwony) oraz przepływnością faktycznie odbieraną przez telewizor, a także REC, gdy kanał jest nagrywany; zegar i datę; co leci **teraz** z godzinami, paskiem postępu, pozostałymi minutami i krótkim opisem; oraz co było **wcześniej**, co będzie **następnie** i **później**. Ponowne INFO / strzałka w lewo albo WSTECZ chowa OSD.

## Nowości w 0.17.0 – stabilne odtwarzanie

* **Uszkodzone pakiety nie przerywają odtwarzania.** Parser MPEG-TS z Media3 kończył cały strumień (`ERROR_CODE_IO_UNSPECIFIED`), gdy trafił na uszkodzony fragment napisów DVB, AC-3, H.264 lub HEVC. Teraz pomijany jest tylko ten fragment. Dotyczy odtwarzacza, aplikacji TV, podglądów i nagrań.
* **Szybszy powrót obrazu:** pierwsze ponowne połączenie po 0,3 s, następne po 1, 2 i 5 s. Komunikat pojawia się dopiero, gdy przerwa trwa dłużej, i mówi po ludzku, co się stało.
* **Tunelowanie:** gdy tor wideo telewizora zawiedzie na kanale dwa razy z rzędu, tunelowanie jest wyłączane do zmiany kanału.
* **Diagnostyka odtwarzania** (*Ustawienia*, na dole): ostatnie problemy z czasem, kanałem i techniczną przyczyną.
* **Nagrania:** *Wznów od…* albo *Od początku*; po błędzie odtwarzanie wraca w to samo miejsce.
* **Wyłącznik czasowy** 30–120 min: przypisz go w *Ustawienia → Skróty pilota*.

Testy: `gradle :app:testDebugUnitTest`; własne nagranie sprawdzisz przez `TS_FILE=/ścieżka/plik.ts`.

## Poprawka w 0.12.1 – przypisywanie przycisków

Okno wyboru akcji pilota ma teraz ograniczoną wysokość, przewijaną listę dostępną strzałkami pilota i zawsze widoczny przycisk zamknięcia. Po otwarciu zaznacza aktualną akcję.

## Nowości w 0.12.0 – personalizacja

W **Ustawieniach** są teraz trzy osobne ekrany: **Edytor OSD**, **Personalizacja karty technicznej** oraz **Skróty pilota**. Dają możliwość zmiany stylu i geometrii nakładki, widocznych wykresów i czasu historii oraz funkcji przytrzymanych lub kolorowych klawiszy. Wartości domyślne zachowują dotychczasowy wygląd i sterowanie. Każdy ekran można przywrócić do ustawień domyślnych.

## Ustawienia

*Ustawienia* na ekranie startowym: OSD przy zmianie kanału, czas wyświetlania (3–15 s), szczegóły techniczne i opis w OSD; szczegółowa karta tunera przy zmianie kanału (domyślnie wyłączona – OSD pokazuje najważniejsze dane; NIEBIESKI nadal włącza ją podczas oglądania); tunelowanie wideo; start razem z telewizorem; zarządzanie serwerami; wersja. Lewa kolumna objaśnia zaznaczoną opcję.

## Klawisze pilota w odtwarzaczu

Góra / CH+ – następny kanał, dół / CH- – poprzedni · cyfry – numer kanału · OK – lista kanałów (w lewo: inny serwer, w prawo: siatka programu) · strzałka w prawo lub GUIDE – siatka programu · strzałka w lewo lub INFO – OSD (i karta tunera, jeśli włączona) · CZERWONY / REC – nagraj bieżącą audycję (ponownie: zatrzymaj) · ZIELONY – ścieżka dźwiękowa · ŻÓŁTY – napisy · NIEBIESKI – karta tunera wł./wył. · przycisk poprzedniego kanału.

**Siatka programu** (także *Program TV* na ekranie startowym): kanały w pionie, czas w poziomie, linia „teraz” i szczegóły zaznaczonej audycji u góry. Góra/dół – kanał, lewo/prawo – audycja, CH+/CH- – strona, OK – szczegóły z nagrywaniem / oglądaniem, CZERWONY – nagraj lub anuluj, ZIELONY – powrót do „teraz”, WSTECZ – zamknij. Niektóre piloty Sony zostawiają przycisk GUIDE dla przewodnika telewizora – strzałka w prawo działa zawsze.

Karta tunera (prawy górny róg, opcjonalna) pokazuje adapter, częstotliwość, synchronizację, trzy małe wykresy – sygnał/SNR, CPU serwera (cały host i proces simply-dvb, wymaga simply-dvb 0.1.13+) oraz przepływność strumienia faktycznie odbieranego przez telewizor (pod spodem przepływność multipleksu) – a także modulację/FEC, BER i liczniki błędów. Wykresy obejmują ostatnie 3 minuty: sygnał/SNR i CPU pochodzą z historii statystyk, którą simply-dvb trzyma w pamięci (co 2 s, 15 minut; simply-dvb 0.1.18+), a przepływność odbieraną mierzy telewizor podczas odtwarzania – wykres jest więc pełny od razu po otwarciu karty.

**Płynny obraz:** *Tunelowanie wideo* (*Ustawienia*, domyślnie włączone) przekazuje dekodowanie i synchronizację obrazu do toru wideo telewizora – tego samego, którego używa wbudowany tuner. Jeśli na jakimś kanale nie ma wtedy obrazu, wyłącz je. Biała linia na karcie tunera pokazuje, co telewizor robi ze strumieniem: rozdzielczość, wyświetlane klatki na sekundę, gubione klatki (na czerwono), bufor i dekoder; ostatnia linia to czasy sterownika w simply-dvb (odczyt statystyk sygnału i najdłuższa przerwa w strumieniu).

**Start razem z telewizorem:** *Uruchamiaj odtwarzacz z telewizorem* (*Ustawienia*) otwiera własny odtwarzacz na ostatnim kanale po starcie telewizora i po wybudzeniu ze stanu czuwania. Android pozwala otworzyć ekran z tła tylko z uprawnieniem *Wyświetlanie nad innymi aplikacjami* – aplikacja otwiera ten ekran ustawień; jeśli telewizor go nie ma, nadaj je raz z komputera: `adb shell appops set io.simplytv SYSTEM_ALERT_WINDOW allow`. Na ekranie głównym jest też drugi kafelek, *simply-tv Na żywo*, który od razu otwiera odtwarzacz. Przycisk TV na pilocie zawsze otwiera wbudowaną aplikację TV telewizora – kanały simply-tv też w niej działają (przez wejście TV).

## Pierwsze uruchomienie

**Najprościej – kod QR:** wpisz tylko adres serwera i wybierz *Paruj kodem QR*. Zeskanuj kod telefonem, zaloguj się do panelu simply-dvb i zatwierdź – serwer utworzy token dostępu dla telewizora, a telewizor sam go pobierze (bez wpisywania tokenu pilotem). Bez telefonu: panel → Dostęp → *Sparuj telewizor* i wpisz 6-znakowy kod z ekranu TV.

Ręcznie:

1. simply-tv otworzy ustawienia serwera: adres serwera simply-dvb, port HTSP (9982), port HTTP
   (9981). W sieci lokalnej użytkownik i hasło nie są potrzebne; spoza domu dowolna nazwa
   użytkownika i **token dostępu** jako hasło (panel simply-dvb → Dostęp → tokeny).
2. *Połącz i wczytaj kanały* – kanały, logotypy i program trafiają do telewizora.
3. Otwórz aplikację TV (Sony: przycisk *TV* / Wejścia) i wybierz źródło **simply-tv**. Kanał
   +/−, numery i przycisk przewodnika działają jak przy wbudowanym tunerze.

## Style ekranu głównego (0.14.0–3)

*Ustawienia → Styl ekranu głównego* to jedenaście różnych stylów, każdy z jednozdaniowym opisem; style z obrazem na żywo mają oznaczenie **WIDEO NA ŻYWO**. Style, które różniły się tylko zaokrągleniem rogów (Zaokrąglony, Kanciasty, Siatka kanałów, Netflix, YouTube TV), zostały scalone, a Studio i Horizon usunięte – wcześniejszy wybór automatycznie przechodzi na najbliższy odpowiednik (Zaokrąglony, Studio i Horizon stają się Standardem).

| Styl | Co to jest |
| --- | --- |
| **Standard** (domyślny) | pierwotny zaokrąglony ekran: duży panel „Oglądaj TV”, cztery kafelki skrótów, serwery i klawisze pilota |
| **Tuner DVB** | duży panel „Oglądaj TV” z kolumną skrótów, kanciasty wygląd dekodera |
| **Multi-view DVB** · na żywo | dwa wyciszone okna na żywo. Przy dwóch i więcej serwerach – serwer w każdym oknie; przy **jednym serwerze – dwa różne kanały** z niego. **CH+ / CH−** zmienia kanał w zaznaczonym oknie (wybór jest zapamiętywany dla każdego okna), OK otwiera pełny ekran |
| **Przegląd kanałów** · na żywo | po lewej lista kanałów z „teraz i potem” i postępem, po prawej **podgląd na żywo podświetlonego kanału** z tytułem, opisem i tym, co dalej. Góra/dół przegląda, OK ogląda, CH± działa z każdego miejsca |
| **Kino na żywo** · na żywo | ostatni kanał gra **wyciszony w tle całego ekranu**, tytuł audycji na obrazie, półprzezroczysta półka skrótów. CH± zmienia kanał w tle, OK go ogląda |
| **Ściana kanałów** | każdy kanał jako karta: co teraz, postęp, co potem, kropki „na antenie” i „nagrywanie” |
| **Boczny pasek** | nawigacja w pasku po lewej, odtwarzacz i serwery po prawej |
| **OLED Minimal** | czysta czerń, duży cienki zegar i same napisy – nic nie świeci w spoczynku |
| **OLED Ambient** · na żywo | wygaszacz: ogromny cienki zegar na tle kanału – **przyciemnionego, rozmytego (Android 12+) i powoli przybliżanego**, brzegi przechodzą w głęboką czerń |
| **OLED Okno** · na żywo | czarny ekran z zegarem i napisami; jedno małe zaokrąglone okno na żywo w **powoli „oddychającej” poświacie** |
| **OLED Orbita** · na żywo | kanał w **świecącym kole** między godziną a audycją, reszta czarna |

Style OLED płynnie wyświetlają obraz po pierwszej klatce (i wygaszają go przy zmianie CH+/CH−), a co minutę przesuwają zawartość o kilka dp, żeby nic nie świeciło stale w tych samych pikselach.

Przegląd kanałów, Kino na żywo, Ściana kanałów i style OLED mają zamiast listy serwerów **przycisk serwera**: OK przełącza na następny serwer (albo otwiera listę serwerów, gdy jest tylko jeden).

## Style OSD

*Ustawienia → Wygląd OSD* to jeden ekran: po lewej wszystkie opcje stylu OSD, po prawej samo OSD, rysowane od nowa po każdej zmianie na przykładowym obrazie (zmierzch albo dzień – do sprawdzenia czytelności); *Podgląd na pełnym ekranie* pokazuje je w prawdziwym rozmiarze. Lewo/prawo zmienia wartość, OK przechodzi do następnej.

| Styl | Pasuje do | Wygląd |
|---|---|---|
| **Klasyczny** | Standard, Boczny pasek | pierwotne OSD: wiersz kanału z logo i znaczkami technicznymi, „teraz” z postępem i opisem, wcześniej · potem · później |
| **Dekoder** | Tuner DVB, Multi-view | kanciasta belka jak w dekoderze: blok numeru w kolorze akcentu, postęp z segmentów, tabelka EPG, pasek kolorowych klawiszy |
| **Kino** | Kino na żywo | bez ramki: duży jasny tytuł na obrazie, cienka linia postępu, czarne pasy z kanałem i zegarem |
| **Karta** | Przegląd kanałów, Ściana kanałów | pływająca karta z osią czasu wcześniej / teraz / potem / później, sąsiednie kanały nad i pod nią, osobny zegar |
| **OLED** | OLED Minimal, OLED Ambient | sama typografia: cienki tytuł, postęp jak kreska, wyśrodkowane albo do lewej |
| **Kapsuła** | OLED Okno, OLED Orbita | zwarta kapsuła, postęp jako pierścień wokół numeru, mniejsze kapsułki z opisem i „potem” |

*Automatycznie* (domyślnie) dobiera styl do stylu ekranu głównego. Każdy styl pamięta własne ustawienia: ilość informacji (minimalna / standardowa / pełna), rozmiar tekstu S–XL, czcionka (Roboto, Condensed, Mono), cień pod tekstem, **gradient wł./wył.**, panel pod tekstem (brak / półprzezroczysty / pełny), krycie, logo kanału, informacje techniczne, opis, zegar, pasek postępu (linia / gruby / segmenty / ukryty), własny przełącznik stylu (kolorowe klawisze, pasy kinowe, sąsiednie kanały, wyśrodkowanie), pozycja, szerokość, margines i zaokrąglenia. Ustawienia OSD z 0.14 przy pierwszym uruchomieniu stają się ustawieniami stylu Klasycznego.

**Serwery tvheadend (0.14.2).** Przy dodawaniu serwera aplikacja rozpoznaje jego oprogramowanie z powitania HTSP (simply-dvb przedstawia się jako `servername = simply-dvb`); serwery dodane wcześniej są rozpoznawane na ekranie startowym z `/api/serverinfo`. Gdy aktywny serwer to **tvheadend**, style oparte na API simply-dvb – Przegląd kanałów, Kino na żywo, Ściana kanałów oraz OLED Ambient / Okno / Orbita – są na liście wyszarzone (*wymaga simply-dvb*), a ekran startowy pokazuje **Standard**. Standard, Tuner DVB, Multi-view DVB, Boczny pasek i OLED Minimal działają z oboma. Wybór jest zapamiętany: po przełączeniu z powrotem na serwer simply-dvb wraca.

**Dane kanałów.** simply-dvb 0.1.24+ podaje wszystko jednym zapytaniem (`/api/simply/lineup`: teraz/potem dla każdego kanału, czy multipleks kanału jest już dostrojony – zielona kropka, podgląd nie zajmie dodatkowego tunera – nagrania i wolne tunery). Ze zwykłym tvheadendem aplikacja bierze listę kanałów z HTSP i `/api/epg/events/grid?mode=now` (bez „potem”, „na antenie” i tunerów).

**Ograniczenia urządzenia.** Style na żywo używają osobnych odtwarzaczy Media3 bez tunelowania i bez dźwięku (Multi-view dwa, pozostałe style na żywo jeden). Jednoczesne odtwarzanie zależy od dekoderów sprzętowych, formatów, wolnych tunerów i sieci. Okno, które nie może grać, pokazuje komunikat, a OK nadal otwiera zwykły odtwarzacz. Odtwarzacze podglądu są **zwalniane po opuszczeniu ekranu startowego**; szybkie naciśnięcia CH± są grupowane, strumień rusza, gdy pilot się zatrzyma. Wideo można wyłączyć w *Ustawienia → Wideo na żywo na ekranie głównym*. Style z jednym strumieniem (Przegląd kanałów, Kino na żywo, OLED Ambient / Okno / Orbita) mogą też grać jego dźwięk: *Ustawienia → Dźwięk w pojedynczym podglądzie* (domyślnie wyłączone; Multi-view zawsze jest wyciszony).

Sprawdzenie bez SDK: `python3 scripts/check-home-layouts.py`; testy: `gradle :app:testDebugUnitTest`. Fokus i dwa dekodery jednocześnie warto sprawdzić na prawdziwym TV.

## Poprawki wyświetlania (0.13.1)

Wybór motywu ma teraz przewijaną listę i **zawsze widoczny przycisk Anuluj**. W DVB Multi-view poszerzono panel skrótów, poprawiono odstępy oraz teksty w wierszach EPG, nagrań, TV i ustawień, tak aby nie nachodziły na siebie. Uporządkowano także kompaktowy przycisk oglądania. Na niższych rozdzielczościach podglądy są niższe, a dodatkowe opisy skrótów ukrywane, żeby zachować miejsce na listę serwerów. Obsługa pilotem i dwa jednoczesne podglądy pozostają bez zmian.
