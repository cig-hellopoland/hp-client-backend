# Odczyt katalogu Biledo

Aktualizacja 2.0.20.36 / Helpdesk 1.6.16: [znaczniki zapisanych powiązań HP na listach partnerów, obiektów i ofert Biledo](2026-11-30-biledo-oznaczenia-powiazan.md), widoczne przed wyborem rekordu i po ponownym wejściu.

Aktualizacja 2.0.20.35 / Helpdesk 1.6.15: [import całego partnera i późniejsze uzupełnianie obiektów, ofert oraz wariantów](2026-11-30-biledo-import-zbiorczy.md). Wymaga nowej migracji trwałych powiązań ofert.

Aktualizacja 2.0.20.34: [pule HT a warianty dostawców zewnętrznych i uprawnienia zadania dostępności](2026-11-30-pule-ht-a-warianty-zewnetrzne.md).

Backend HP udostępnia Helpdeskowi katalog partnerów, miejsc, wydarzeń, terminów i ich cenników. Odczyty wymagają roli `admin` albo `root`. Dane katalogowe są pobierane na żądanie. Operator może tworzyć i przypinać rekordy HP oraz zapisywać warianty, ceny i publikację przez zakładkę integracji. Szczegóły procesu zakupowego i migracji opisuje `external-ticket-sales.md`.

Od wersji backendu **2.0.20.29** konfigurację można podać w tym samym pliku `local.runtime.properties`, z którego korzysta reszta backendu. W istniejącym wdrożeniu TST jest to hostowy `/srv/hpl/tst/config/hpl-tst.config.properties`, już montowany do kontenera i wskazany przez `-Dlocal.runtime.properties=...`.

```properties
biledo.environment=sandbox
biledo.clientUuid=<CLIENT UUID z danych sandbox>
biledo.clientKey=<CLIENT KEY z danych sandbox>
biledo.enableSandboxCheckout=true
```

Wartości wpisujemy bez cudzysłowów i bez nawiasów `< >`. Zmiana pliku wymaga ponownego uruchomienia backendu. Przy istniejącym montowaniu i parametrze JVM nie trzeba zmieniać `docker run`, dodawać `--env-file` ani zmiennych kontenera. Klucz i UUID są maskowane w logowaniu konfiguracji.

Zachowano zgodność ze zmiennymi środowiskowymi. Każdy wpis w properties ma pierwszeństwo przed odpowiadającą zmienną; jawnie pusty wpis nie przywraca wartości z otoczenia:

| Właściwość | Dotychczasowa zmienna | Znaczenie |
| --- | --- | --- |
| `biledo.environment` | `BILEDO_ENVIRONMENT` | `sandbox` do testów lub `production` z osobnymi danymi |
| `biledo.clientUuid` | `BILEDO_CLIENT_UUID` | Identyfikator klienta Biledo B2B |
| `biledo.clientKey` | `BILEDO_CLIENT_KEY` | Klucz klienta danego środowiska |
| `biledo.enableSandboxCheckout` | `BILEDO_ENABLE_SANDBOX_CHECKOUT` | `true` włącza zakup wyłącznie w sandboxie; domyślnie wyłączony |

Konfiguracja jest ładowana także wtedy, gdy katalog Biledo zostanie wywołany przed innymi usługami backendu. Adres API nadal wynika z wybranego środowiska; flaga zakupowa nie odblokowuje produkcyjnej sprzedaży.

Brak konfiguracji daje HTTP 503. Błędy połączenia oraz nieoczekiwane odpowiedzi dostawcy dają HTTP 502 z ogólną informacją dla operatora. Token Biledo jest przechowywany tylko w pamięci backendu. Przy HTTP 401 backend odświeża token i raz ponawia odczyt.

Ścieżki API poniżej są względne wobec `/v1/helpdesk/integrations/biledo`:

- `GET /partners`
- `GET /partners/{partner}/venues`
- `GET /partners/{partner}/events`
- `GET /partners/{partner}/events/{event}/terms`
- `GET /terms/{term}/prices`

Listy zwracają `items`, a strony również `page`, `pageSize`, `hasMore` oraz `total`, jeśli Biledo podało łączną liczbę rekordów. Parametr `page` zaczyna się od 1. Cena `price` w cenniku oznacza koszt B2B. Flaga `available` to stan w katalogu Biledo, nie liczba wolnych miejsc.

Cennik zawiera `choices`: grupy miejsc numerowanych lub konkretne pule nienumerowane. Miejsca są odczytywane ze wszystkich stron katalogu. Dla limitowanych/numerowanych ofert dopasowanie grupy wymaga aktualnego odczytu miejsc dla terminu; awaria tego odczytu blokuje import takiego wariantu. Operator sam wybiera pozycję do importu. System nie dopisuje kolejnych terminów ani nie publikuje oferty w tle. Regularnie sprawdzana jest wyłącznie dostępność zapisanych wariantów.

## Istniejące rekordy i konflikty importu

Przed utworzeniem nowego rekordu Helpdesk pokazuje możliwe duplikaty w HP. Podpowiedzi uwzględniają nazwy bez rozróżniania wielkości liter, polskich znaków, spacji i interpunkcji oraz dopasowanie fragmentu nazwy. To wskazówki do decyzji operatora, a nie automatyczne stwierdzenie tożsamości.

- Partnerzy: nazwa i podany e-mail; dodatkowe wyszukiwanie po nazwie, e-mailu lub NIP zapisanym w HP. Katalog Biledo używany w tym przebiegu nie dostarcza NIP — operator może wpisać go jako kryterium wyszukania.
- Obiekty: nazwa albo zgodne miasto i ulica, wyłącznie wśród obiektów wcześniej powiązanego partnera HP (od backendu 2.0.20.32). Ręczne wyszukiwanie również nie wykracza poza tego partnera. Do podpięcia dopuszczony jest tylko aktywny, niezablokowany obiekt; wynik pokazuje właściciela.
- Oferty: nazwa i istniejące powiązanie wydarzenia w wybranym obiekcie HP. Wynik pokazuje dostawcę i publikację. Oferta HT jest widoczna jako ostrzeżenie; nie można podpiąć do niej Biledo ani zmienić jej dostawcy. Inne wydarzenie, miejsce lub środowisko również wykluczają podpięcie.

Odczyty wymagają roli `root` albo `admin`:

- `GET /partners/{partner}/matches?email=...&search=...`
- `GET /partners/{partner}/venues/{venue}/matches?search=...`
- `GET /offers/matches?sightId=...&partner=...&event=...&venue=...&name=...&search=...` (`venue` opcjonalne).

Odpowiedź zawiera `candidates`, `reviewToken`, `linkedId` i `more`. Pokazujemy maksymalnie 50 wyników. Dotychczasowe powiązanie i wyniki dodatkowego wyszukania mają pierwszeństwo. Podobny rekord można wybrać przyciskiem „Podepnij istniejący”. Nowy rekord przy znalezionych podobieństwach wymaga osobnego potwierdzenia operatora. Brak odpowiedzi nie jest traktowany jak brak duplikatów.

Tworzenie nowego partnera, obiektu lub oferty wymaga aktualnego `reviewToken` w dotychczasowym żądaniu zapisu. Token dotyczy danych źródłowych i listy podpowiedzi z ich bieżącym stanem; dodatkowe wyszukiwanie nie zmienia tego zakresu. Przy zmianie danych albo wyniku trzeba ponowić sprawdzenie. Przypięcie jawnie wskazanego ID i ponowny import zapisanego UUID pozostają idempotentne i przechodzą walidację powiązań. Potwierdzenie nowego rekordu nie omija konfliktu identycznego e-maila partnera.

Zapisy importów są serializowane transakcyjną blokadą PostgreSQL. W obrębie tej blokady ponownie odczytujemy powiązania i podpowiedzi. Gdy inny import utworzył już pasujący rekord, wcześniejsze potwierdzenie jest nieważne; nie powstaje drugi rekord. Dotyczy to ścieżki importów zewnętrznych, nie wszystkich edytorów HP. Nie dodano migracji ani automatycznego scalania.

Test `ExternalCatalogPostgresTest` sprawdza rzeczywiste zapytania i równoczesne importy na lokalnym PostgreSQL. Jest domyślnie pomijany. Uruchomienie: ustawić `HP_CATALOG_TEST_JDBC=jdbc:postgresql://127.0.0.1:PORT/BAZA?user=UZYTKOWNIK` na jednorazowej bazie lokalnej i uruchomić `mvn -Ptst -Dtest=ExternalCatalogPostgresTest test`. Test tworzy i usuwa własny schemat; nie przyjmuje adresu zdalnej bazy.

## Słownik dostawców

Przed wdrożeniem backendu należy wykonać migrację `src/main/resources/sql/add_ticket_provider_dictionary.sql` w bazie HP. Tworzy tabelę `ticket_provider` z kodami `HELLOTICKET` i `BILEDO` oraz klucz obcy `sightevent.ticket_provider_code`. Oznacza istniejące oferty, których `portal_id` wskazuje na portal HelloTicket. Oferty bez takiego powiązania zachowują brak kodu i wymagają sprawdzenia przed przełączeniem synchronizacji. Nowa oferta tworzona dotychczasową ścieżką otrzymuje `HELLOTICKET`.

`GET /v1/helpdesk/integrations/ticket-providers` zwraca słownik administratorom. Kod jest stałym identyfikatorem, a nazwa służy do wyświetlania. Rejestracja kolejnego kodu nie uruchamia integracji. Do sprzedaży potrzebny jest adapter i konfiguracja dostawcy. Konto dostawcy i środowisko są danymi konfiguracji i powiązań, a nie częścią kodu słownikowego.


## Oznaczenia systemów na zwykłych ekranach — backend 2.0.20.30

`GET /helpdesk/catalog/providers/{kind}?ids=1,2` zwraca listę `{id, providers: [{code, name, environment}]}`. `kind` to wyłącznie `partners`, `sights` lub `offers`. Odczyt przyjmuje 1–200 dodatnich ID typu Long, usuwa powtórzenia i nie przyjmuje nazw dowolnych encji. Zwraca tylko istniejące rekordy w zakresie dostępu operatora. Role odczytu są takie jak dla list Helpdesku: root, admin, salesman, helpdesk_partner_manager, helpdesk_content_manager, helpdesk_support. Nie udostępniamy endpointu klientom publicznego marketu ani kontom partnerów.

Przed odczytem metadanych nakładamy istniejące reguły `HelpdeskAccessService` odpowiednio dla partnerów, obiektów i ofert. Odczyt to jedno zapytanie identyfikatorów z zakresem dostępu i jedno zbiorcze zapytanie metadanych, niezależnie od liczby ID w partii. Nie modyfikuje powiązań, dostawcy ani konfiguracji synchronizacji, nie łączy się z API dostawców.

Znaczenie danych:

- Partner: zapisane `external_partner_link`, dodatni `partner.hptid` jako powiązanie HelloTicket oraz dostawcy ofert obiektów tego partnera.
- Obiekt: zapisane `external_venue_link` oraz dostawcy ofert tego obiektu. Nie dziedziczy automatycznie wszystkich powiązań partnera.
- Oferta: rzeczywisty `sightevent.ticket_provider_code`; środowiska pochodzą wyłącznie z wariantów o tym samym kodzie dostawcy. Nie zgadujemy dostawcy po nazwie, partnerze ani braku danych. Brak kodu oznacza brak przypisanego dostawcy.

Nazwy są odczytywane z `ticket_provider.display_name`; kod pozostaje identyfikatorem, a przy brakującej nazwie jest etykietą zastępczą. Dowolny kolejny kod słownikowy i wiele środowisk są obsługiwane bez zmian w interfejsie. Powiązania nie oznaczają wyłącznego pochodzenia partnera/obiektu ani włączenia sprzedaży. Istniejące, również nieaktywne oferty mogą nadal dokumentować powiązanie z systemem.

Wdrożenie: backend 2.0.20.30 → Helpdesk 1.6.11. Korzystamy z wcześniej przygotowanych tabel Biledo i słownika dostawców; ta zmiana nie dodaje migracji i nie wymaga WP ani zmiany wspólnego DTO. Zbiorczy endpoint jest osobny, aby nie zmieniać odpowiedzi marketu ani procesu zakupowego.

Sprawdzenie lokalne obejmuje walidację partii, zakresy dostępu, role, brak danych, kilku dostawców/środowisk oraz rzeczywiste zapytania wszystkich trzech rodzajów na odizolowanym PostgreSQL 18. Opcjonalny test bazy wymaga `HP_CATALOG_TEST_JDBC` wskazującego wyłącznie `127.0.0.1`; tworzy i usuwa własny schemat testowy. Nie sprawdzano działającego wdrożenia TST ani PROD.

Wynik lokalnej regresji: 66 testów backendu bez błędów i pominięć (Biledo, obsługa zewnętrzna, powiadomienia płatności i nowe metadane), w tym odczyt na PostgreSQL; po dopasowaniu wyjątków walidacji do istniejącej obsługi błędów HP ponownie przeszło wszystkich 8 testów nowych metadanych. Kompilacja na JDK 21 przeszła. Nie przygotowano WAR-a ani paczki Helpdesku — budowę i wdrożenie wykonuje operator.


## Obiekty tylko powiązanego partnera HP — backend 2.0.20.32

Po powiązaniu partnera Biledo z partnerem HP ograniczamy SQL dopasowania obiektów do `s.partner_id` tego partnera. Warunek obejmuje wszystkie alternatywy dopasowania: nazwę, adres, wyszukiwanie ręczne oraz odczyt zapisanego powiązania. Nakładamy go przed sortowaniem i limitem 51 rekordów (50 wyników i flaga dalszych wyników). Podobne obiekty innych partnerów nie pojawiają się jako nieaktywne sugestie i nie wypychają właściwych obiektów poza pierwszą stronę. Nie zmienia się dopasowywanie partnerów ani ofert, które już było ograniczone do wybranego obiektu.

Gdy zapisane powiązanie miejsca Biledo wskazuje obiekt innego partnera HP, odczyt kończy się konfliktem z opisem konieczności wyjaśnienia powiązania. Nie traktujemy tego przypadku jako braku dopasowań i nie wydajemy zatwierdzenia utworzenia nowego obiektu. Zablokowane lub nieaktywne obiekty właściwego partnera nadal są widoczne z wyłączonym wyborem. Kontrola właściciela przy zapisie powiązania pozostaje niezależnym zabezpieczeniem.

Logika korzysta z kodu dostawcy i środowiska przekazanych do ogólnego serwisu katalogowego — nie ogranicza się do kodu Biledo. Odczyt nie tworzy rekordów, nie zmienia właściciela i nie publikuje ofert.

Do wdrożenia tej zmiany potrzebny jest tylko backend HP 2.0.20.32 z brancha Biledo. Zawiera również wcześniejszą poprawkę uprawnień ofert 2.0.20.31. Ta zmiana nie wymaga migracji, modyfikacji WP ani nowej wersji Helpdesku; przygotowana wersja Helpdesku 1.6.12 z przewijaniem list pozostaje aktualna. Nie wdrażano nic na serwer.

Weryfikacja lokalna: 19 testów bez błędów i pominięć, w tym dwa testy PostgreSQL. Scenariusz obiektów zawiera ponad 60 podobnych rekordów obcego partnera, wyszukiwanie ręczne po innej nazwie, poprawne zapisane powiązanie i zapisane powiązanie do obcego obiektu; zachowano regresję współbieżnego importu oraz ochrony właściciela przy zapisie. Nie potwierdzono jeszcze odpowiedzi wdrożonego API TST.


## Widoczność publiczna i dane opisowe — 2.0.20.33

Publiczny katalog, wyszukiwarka i oferta obiektu używają reguł właściwego dostawcy, zamiast wymagać puli HT od Biledo. Import nowego obiektu/oferty zachowuje dostępny opis, bez nadpisywania treści istniejących rekordów HP. [Szczegóły, rzeczywista zawartość sandboxa i kolejność wdrożenia](2026-11-30-biledo-widocznosc-i-dane-katalogu.md).
