# Import całego partnera i uzupełnianie katalogu Biledo

## Zakres — backend 2.0.20.35, Helpdesk 1.6.15

W Integracje → Biledo dodano zakładkę „Import zbiorczy i uzupełnianie”. Operator może utworzyć partnera HP lub wybrać istniejącego, następnie zaimportować wszystkie jego obiekty i oferty. Ten sam tryb służy później do dodawania samych obiektów albo ofert do powiązanych obiektów. Można zawęzić zakres do jednego obiektu wybieranego po nazwie.

Nie dodano importu cyklicznego, automatycznej publikacji ani automatycznego włączania wariantów. Odczyty katalogowe, w tym kolejne strony, są wykonywane na potrzeby podglądu operatora. Import jest uzupełniający: nie usuwa rekordów, nie nadpisuje ręcznych danych HP, cen, włączenia wariantów ani publikacji istniejących ofert.

## Przebieg dla operatora

1. Wybierz partnera Biledo. Sprawdź podobne rekordy HP i podepnij właściwy albo świadomie utwórz nowego, podając e-mail. Samo powiązanie partnera jest osobnym zapisem.
2. Wybierz zakres: „Wszystkie obiekty i oferty partnera”, „Tylko obiekty do partnera” albo „Oferty do powiązanych obiektów”. Opcjonalnie wybierz konkretny obiekt Biledo.
3. Pobierz podgląd. Odczyt obejmuje wszystkie strony miejsc, wydarzeń i terminów. Cenniki pobierane są dla przyszłych, dostępnych terminów. Podgląd nie zapisuje danych HP i przy błędzie nie udaje kompletnego katalogu.
4. Dla obiektów sprawdź podobne rekordy HP w ramach powiązanego partnera, wybierz istniejący albo potwierdź nowy. Możesz odznaczyć pozycje. Zatwierdź wybrane obiekty jednym przyciskiem. W trybie samych ofert nie tworzymy brakujących obiektów — najpierw trzeba je powiązać albo zaimportować osobno.
5. Dla ofert sprawdź istniejące rekordy w odpowiednim obiekcie. Zaznacz oferty i warianty oraz sprawdź ceny. Domyślnie zaznaczony jest cały dostępny zakres. Termin ustala powiązanie wydarzenia z obiektem Biledo; jedno wydarzenie w różnych miejscach jest rozpatrywane osobno. Nazwy nie służą do automatycznego łączenia rekordów.
6. Gdy wydarzenie nie ma terminów wskazujących obiekt, wybierz go ręcznie z zaimportowanych/powiązanych obiektów. Można zapisać ofertę roboczą bez wariantów. Gdy pojawią się terminy, ponowny import do tego obiektu uzupełni tę samą ofertę.
7. Zatwierdź oferty i warianty drugim przyciskiem. Nowe oferty są robocze, nowe warianty wyłączone. Włączenie wariantów i publikacja pozostają osobnymi operacjami w dotychczasowym widoku integracji.

Cena detaliczna jest proponowana wyłącznie z `suggested_sell_price` Biledo. Brakującą cenę operator uzupełnia ręcznie albo odznacza wariant. `price` Biledo jest pokazywane jako cena zakupu B2B i nie jest automatycznie kopiowane do ceny detalicznej. Istniejący wariant rozpoznawany jest po identyfikatorach źródłowych; jego cena i ustawienia pozostają zachowane również po zmianie ceny sugerowanej.

## Powiązania i powtarzanie importu

Nowa tabela `external_offer_link` ma tożsamość `(provider_code, environment, partner_ref, event_ref, venue_ref)` i unikalne `offer_id`. Brak miejsca historycznego jest normalizowany do pustego ciągu. Powiązanie istnieje niezależnie od terminów i wariantów. Wspólna usługa `ExternalOfferCatalog` blokuje transakcję importu tym samym advisory lockiem co istniejące importy i ponownie sprawdza przegląd duplikatów przy tworzeniu. Nie można zmienić dostawcy istniejącej oferty ani przypiąć jej do innego wydarzenia/obiektu/środowiska.

Nowy `POST /helpdesk/integrations/biledo/offers/draft` sprawdza partnera i obiekt źródłowy, przynależność wydarzenia oraz powiązanie obiektu HP, po czym tworzy lub rozpoznaje ofertę bez wymagania terminu i ceny. Nadal wymaga root/admin. `POST /drafts` korzysta ze wspólnej tożsamości przy dodawaniu wariantu, także w dotychczasowym imporcie pojedynczym. Odczyt wariantów udostępnia identyfikatory terminu, biletu, miejsca/grupy i numeracji, aby import zbiorczy mógł pominąć już zapisane pozycje. Oznaczenia zwykłych list i szczegółów pokazują środowisko również dla oferty bez wariantów.

Kolejne zapisy wykonywane są po jednym żądaniu, bez długiej transakcji obejmującej cały katalog i bez równoległego zalewania API Biledo. Po częściowym błędzie zapisane rekordy pozostają. Ekran pokazuje wynik i błąd każdej pozycji; po poprawie można ponowić niezapisane pozycje. Ponowienie w obrębie częściowo zapisanej oferty odczytuje aktualne warianty i pomija te już obecne. Zamknięcie widoku zatrzymuje dalsze żądania po zakończeniu trwającego. Po ponownym wejściu trzeba odczytać podgląd; trwałe powiązania pozwalają rozpoznać zapisane rekordy. Nie ma atomowego wycofania całego partnera ani zadania wykonywanego w tle po zamknięciu Helpdesku.

## Migracja i wdrożenie TST

Kolejność:

1. Wykonać `src/main/resources/sql/add_external_offer_catalog_links.sql` po siedmiu wcześniejszych migracjach Biledo.
2. Wdrożyć backend HP 2.0.20.35 z `codex/biledo-integration`.
3. Wdrożyć Helpdesk 1.6.15 z `codex/biledo-integration`.

Nie jest potrzebna zmiana WP ani konfiguracji Biledo. WAR i paczkę Helpdesku przygotowuje użytkownik. Przy istniejącej bazie TST wystarczy nowa migracja — nie trzeba ponawiać starego wdrożenia. Skrypt przygotowujący przyszłe pełne migracje uwzględnia także nową tabelę; nie generowano ponownie paczek WP.

Po skopiowaniu nowego pliku SQL do `~/tmp` polecenie na serwerze TST:

```bash
sudo -u postgres psql -X -v ON_ERROR_STOP=1 -d hellopoland_tst -c 'SET ROLE hellopoland_tst' -f "$HOME/tmp/add_external_offer_catalog_links.sql"
```

Rola jest istotna: nowa tabela ma należeć do roli aplikacji, analogicznie do poprzednich migracji. Skrypt przenosi istniejące powiązania z wariantów, jest transakcyjny i można go powtórzyć. Niejednoznaczne powiązania historyczne przerywają całość na ograniczeniu unikalności — nie wybieramy przypadkowej oferty.

## Weryfikacja

Sprawdzono lokalne testy backendu z rzeczywistym PostgreSQL w jednorazowych schematach: trwałość tożsamości pustej oferty, ponowienia, dostawcę i obiekt, niezgodne stare warianty, powtórzenie migracji, niejednoznaczne dane oraz oznaczenia środowiska bez wariantów. Testy Helpdesku obejmują pełne strony katalogu, zakresy, brak automatycznego zapisu/publikacji, ręczny wybór obiektu, cenę sugerowaną i brakującą, częściowy zapis, ponowienie, anulowanie widoku i blokadę tworzenia obiektów w trybie samych ofert.

W Chromium na lokalnych atrapach sprawdzono dwa obiekty, dwa warianty i ofertę bez terminów oraz ręczną zmianę jej przypisania. Przy 390 px nie było poziomego przepełnienia. Podglądy są w nadrzędnym `output/biledo-bulk-import/`. Terminy i dane z podglądu są testowe. Nie wykonywano importu do TST, zakupów ani publikacji na rzeczywistych systemach.

Wynik końcowy: 126 testów backendu (bez pominięć), 111 testów Helpdesku i ESLint zmienionych komponentów przeszły. Sprawdzono też składnię utrzymywanych skryptów migracyjnych, bez regenerowania paczek. Powiązania starszych wariantów są rozpoznawane również podczas importu, niezależnie od backfillu migracji; konflikt ze stabilnym powiązaniem przerywa zapis zamiast tworzyć drugą ofertę.
