# Odczyt katalogu Biledo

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
- Obiekty: nazwa albo zgodne miasto i ulica, także wśród obiektów innych partnerów. Wynik pokazuje właściciela. Do podpięcia dopuszczony jest tylko aktywny, niezablokowany obiekt właściwego partnera.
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
