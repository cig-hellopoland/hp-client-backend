# Odczyt katalogu Biledo

Backend HP udostępnia Helpdeskowi katalog partnerów, miejsc, wydarzeń, terminów i ich cenników. Odczyty wymagają roli `admin` albo `root`. Dane katalogowe są pobierane na żądanie. Operator może tworzyć i przypinać rekordy HP oraz zapisywać warianty, ceny i publikację przez zakładkę integracji. Szczegóły procesu zakupowego i migracji opisuje `external-ticket-sales.md`.

Konfigurację przekazujemy procesowi backendu przez zmienne środowiskowe:

| Zmienna | Wartość |
| --- | --- |
| `BILEDO_ENVIRONMENT` | `sandbox` do testów lub `production` z osobnymi danymi produkcyjnymi |
| `BILEDO_CLIENT_UUID` | Identyfikator klienta Biledo B2B dla wybranego środowiska |
| `BILEDO_CLIENT_KEY` | Klucz klienta przekazywany z konfiguracji sekretów danego środowiska |

Brak konfiguracji daje HTTP 503. Błędy połączenia oraz nieoczekiwane odpowiedzi dostawcy dają HTTP 502 z ogólną informacją dla operatora. Token Biledo jest przechowywany tylko w pamięci backendu. Przy HTTP 401 backend odświeża token i raz ponawia odczyt.

Ścieżki API poniżej są względne wobec `/v1/helpdesk/integrations/biledo`:

- `GET /partners`
- `GET /partners/{partner}/venues`
- `GET /partners/{partner}/events`
- `GET /partners/{partner}/events/{event}/terms`
- `GET /terms/{term}/prices`

Listy zwracają `items`, a strony również `page`, `pageSize`, `hasMore` oraz `total`, jeśli Biledo podało łączną liczbę rekordów. Parametr `page` zaczyna się od 1. Cena `price` w cenniku oznacza koszt B2B. Flaga `available` to stan w katalogu Biledo, nie liczba wolnych miejsc.

Cennik zawiera `choices`: grupy miejsc numerowanych lub konkretne pule nienumerowane. Miejsca są odczytywane ze wszystkich stron katalogu. Dla limitowanych/numerowanych ofert dopasowanie grupy wymaga aktualnego odczytu miejsc dla terminu; awaria tego odczytu blokuje import takiego wariantu. Operator sam wybiera pozycję do importu. System nie dopisuje kolejnych terminów ani nie publikuje oferty w tle. Regularnie sprawdzana jest wyłącznie dostępność zapisanych wariantów.

## Słownik dostawców

Przed wdrożeniem backendu należy wykonać migrację `src/main/resources/sql/add_ticket_provider_dictionary.sql` w bazie HP. Tworzy tabelę `ticket_provider` z kodami `HELLOTICKET` i `BILEDO` oraz klucz obcy `sightevent.ticket_provider_code`. Oznacza istniejące oferty, których `portal_id` wskazuje na portal HelloTicket. Oferty bez takiego powiązania zachowują brak kodu i wymagają sprawdzenia przed przełączeniem synchronizacji. Nowa oferta tworzona dotychczasową ścieżką otrzymuje `HELLOTICKET`.

`GET /v1/helpdesk/integrations/ticket-providers` zwraca słownik administratorom. Kod jest stałym identyfikatorem, a nazwa służy do wyświetlania. Rejestracja kolejnego kodu nie uruchamia integracji. Do sprzedaży potrzebny jest adapter i konfiguracja dostawcy. Konto dostawcy i środowisko są danymi konfiguracji i powiązań, a nie częścią kodu słownikowego.
