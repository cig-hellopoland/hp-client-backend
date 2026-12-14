# Biledo w HP 2.0.20.44

## Wdrożenie TST 13 grudnia 2026

Na GREEN potwierdziłem zgodność sumy WAR z manifestem wydania. Operator przełączył TST na obraz `hpl-backend:rel-20261213_174011` na porcie 8180. WildFly zwrócił `hellopoland.war false true OK` oraz skrypt potwierdził `HP_SWITCH_OK`. Kopia kontenera 2.0.20.43 to `hello_poland_tst__old_20261213_174240`.

Po przełączeniu sprawdziłem przez `https://t1.api.hello-poland.pl/v1/` filtry, oferty i dostępne dni oferty 702. Wszystkie trzy odczyty zwróciły HTTP 200. Otrzymałem 14 kategorii, 520 ofert i 11 terminów. GET `helpdesk/integrations/biledo/periods` bez logowania zwrócił 401. Po zalogowaniu do kandydata 1.6.21 sprawdziłem aktualizację licznika i czasu w podglądzie na 90 dni dla HP 375. Odczyt zakończył się o 17:49:16 po około 110 s. Otrzymałem 306 wejść i 612 istniejących wariantów. Nie uruchamiałem zapisu.

## Zmiany w imporcie

W wydaniu 2.0.20.44 używam tabeli z 2.0.20.43 bez nowej migracji. W czasie pracy w GET zadania zwracam liczbę sprawdzonych wejść `checkedTerms`, ich łączną liczbę `totalTerms` i czas `checkedAt` w UTC. Po ustaleniu liczby wejść zapisuję pierwszy odczyt, potem odświeżam postęp przy kończeniu wejść co około 3 sekundy i po ostatnim. Wliczam też sprawdzone terminy z błędami. Końcowy wynik rozdziela błędy od zapisanych pozycji. Na starcie kolejnego przebiegu usuwam stare liczniki. Informacje o postępie zapisuję na wątku zadania z kontrolą wersji.

W sandboxie używam domyślnie trzech równoległych odczytów, na produkcji jednego. Opcjonalny parametr `biledo.period.parallelism` lub `BILEDO_PERIOD_PARALLELISM` przyjmuje liczby 1–4. Niepoprawna wartość uruchamia odczyt pojedynczy. Dla 2–4 używam domyślnego ManagedExecutorService WildFly. Ograniczam liczbę równocześnie przetwarzanych wejść i współdzielę odczyty cenników, regulaminów i ustawień w obrębie jednego przebiegu. Zapis do bazy wykonuję w kolejności kalendarza. HTTP 429 przerywa skan przed zapisem ofert. Przy pojedynczym błędzie szczegółów terminu zachowuję pozostałe wyniki. Nie uruchamiam kilku importów w celu przyspieszenia.

Na próbie 309 wejść z symulowanym opóźnieniem 7 ms dla odczytu miejsc otrzymałem 618 identycznych wariantów. Wynik wyniósł 4313 ms dla jednego i 1715 ms dla trzech równoległych odczytów. Na TST czas trzeba zmierzyć osobno.

## Podstawa z wydania 2.0.20.43

Gałąź `codex/biledo-integration`, stan lokalny z 13 grudnia 2026. Przygotowałem obsługę importów w istniejącym WAR HP. Wdrożenie wymaga `src/main/resources/sql/add_biledo_period_import.sql` po utworzeniu powiązań `external_offer_link`. Na TST używam wariantu z kontrolą nazwy bazy i roli w `output/biledo-import-okresowy/10-import-okresowy-tst.sql`. Skrypt wykonuje operator w DBeaverze. Nie uruchamiam SQL w trakcie startu aplikacji.

## API i wykonanie

Uprawnienia root i admin. Wszystkie operacje są w `/helpdesk/integrations/biledo/periods` pod dotychczasowym prefiksem v1.

| Metoda | Cel |
| --- | --- |
| GET | Odczytuję aktywne obiekty z powiązaniem partnera i obiektu w bieżącym środowisku oraz ostatnie 100 zadań, z pierwszeństwem dla aktywnych. |
| POST | Zlecam podgląd dla `sight`, `partner`, `venue`, `days`, `from`, `to`. Daty w formacie YYYY-MM-DD. |
| GET /{id} | Zwracam stan, postęp, wynik i do 30 ostatnich zakończonych przebiegów. Nie wysyłam zapisanych reguł zatwierdzenia. |
| POST /{id}/SAVE | Zapisuję listę zatwierdzonych wydarzeń, wyłączenia dni, ceny w groszach i opcjonalny harmonogram. |
| POST /{id}/ENABLE | Włączam pasujące warianty tego zadania. Opcjonalne autoEnable dotyczy kolejnych przebiegów harmonogramu. |
| POST /{id}/RETRY | Ponawiam odczyt i uzupełniam braki według zatwierdzonych reguł. |
| POST /{id}/STOP | Wyłączam harmonogram. Zachowuję ceny, warianty i stan publikacji. |

Każda komenda po podglądzie wymaga aktualnego numeru `revision`. Zlecenia przechowuję w `biledo_period_import`. Co 10 sekund timer WildFly podejmuje jedno zadanie. Po 10 minutach bez oznak działania można je przejąć. Kontrola wersji i blokada w transakcji chronią zapis po przejęciu zadania. Dla tej samej kombinacji środowiska, partnera i obiektu dopuszczam jedno zadanie oczekujące lub aktywne i jeden harmonogram. Po poprawnym przebiegu wyznaczam następne wykonanie o 04.00 w Europe/Warsaw, po błędzie całego zadania cyklicznego próbuję ponownie po godzinie.

## Zasady danych

- Odczytuję kalendarz partnera stronami do 1000 pozycji. Wybieram przyszłe aktywne wejścia z pasującym obiektem i wydarzeniem. Nie tworzę brakujących godzin. Okres własny obejmuje wskazany ostatni dzień, maksymalnie rok. W harmonogramie kroczącym wybieram od dziś 30, 90, 180 lub 365 dni.
- Ceny, układy, grupy i regulaminy pobieram raz dla danego zasobu w przebiegu. Dla numeracji i limitów nadal sprawdzam zasób miejsc konkretnego terminu. Godziny sprzedaży i stan miejsc są weryfikowane odrębnie przed sprzedażą. Odczyt kalendarza nie oznacza rezerwacji.
- Przed zapisem ponawiam odczyt. W transakcji pojedynczego wydarzenia ponownie sprawdzam powiązanie i zgodność sugestii. Używam tej samej blokady co ręczny import. Błąd jednego cennika nie blokuje innych cenników, błąd zapisu wycofuje dane tego wydarzenia. Błąd wspólnego katalogu może przerwać całe zadanie. Ponowienie jest bezpieczne dla wcześniej dodanych wariantów.
- Porównuję termin, taryfę oraz grupę numerowaną lub konkretne miejsce bez numeracji. Zapisuję identyfikator zadania i skrót warunków reguły. Ręczna zmiana odłącza wariant od automatycznej aktywacji. Zmiana reguły przy tym samym kluczu wyłącza wariant zarządzany przez import i oznacza go do sprawdzenia. Nowa reguła wymaga nowego podglądu i ceny. Nie zmieniam ceny detalicznej istniejącego wariantu.
- Publikacja pozostaje osobną decyzją w istniejącym API. Import nie zmienia źródła ofert HT. Synchronizacja dostępności co pięć minut uwzględnia włączone przyszłe warianty opublikowanych ofert i zapisuje wyniki grupami po maksymalnie 100 opcji. Dane starsze niż 10 minut tracą ważność. Przed większą aktywacją trzeba zmierzyć pełny cykl na TST, szczególnie dla miejsc numerowanych.

Przy wycofaniu wyłączam harmonogram i przywracam poprzednie wersje aplikacji. Nie usuwam tabeli i kolumn podczas wycofania WAR. Starszy backend nadal widzi dodane warianty, więc w razie potrzeby należy osobno wyłączyć je lub wycofać publikację. Nie zmieniam HT ani konfiguracji płatności.
