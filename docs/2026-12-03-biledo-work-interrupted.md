# Zatrzymanie zamówienia 785 i dokładność czasu blokady zadania

## Stan odczytany z TST

3 grudnia 2026 operator zgłosił zatrzymanie zakupu biletu oferty HP 644 na 4 grudnia o 09:00. Helpdesk pokazał `REVIEW`, powód `WORK_INTERRUPTED`, brak numeru rezerwacji dostawcy i oczekiwanie na wpłatę. Odczyt SQL operatora potwierdził dla zamówienia **785** brak `provider_total`, `provider_order_ref` i `paid_at`, `processing=false`, datę aktualizacji `2026-12-03 13:44:50.002913+01`.

Puste kwota B2B i numer dostawcy wskazują zatrzymanie przed zapisaniem wyniku wyceny. Sam stan `REVIEW` nie oznacza odrzucenia zakupu przez Biledo. Nie ponawiano rezerwacji, płatności ani `payoff` i nie modyfikowano tego zamówienia.

## Przyczyna w kodzie i odtworzenie

`ExternalCheckoutTransactions.claim` tworzy osobną transakcję i zapisuje `nextCheckAt` jako identyfikator czasowy blokady zadania. Worker zwraca wynik w kolejnej transakcji. `complete` i `fail` porównują dokładnie czas przeniesiony w obiekcie workera z czasem ponownie odczytanym z bazy.

`Instant.now()` może zawierać nanosekundy, natomiast kolumna PostgreSQL przechowuje mikrosekundy. Lokalny test JDBC potwierdził zmianę `2026-12-03T12:44:50.123456789Z` na `2026-12-03T12:44:50.123457Z`. Przed poprawką test procesu po takim odczycie pozostawiał `QUOTE`, pomijając zapis kwoty i przejście do `RESERVE`. Po wygaśnięciu dwuminutowej blokady taki rekord przechodzi do `REVIEW / WORK_INTERRUPTED`. Jest to odtworzony mechanizm zgodny ze stanem zamówienia 785, bez odtwarzania zakupu u dostawcy.

Analogiczne porównanie czasu występuje w `claimReconciliation` oraz przy zapisie wyniku i próby zwrotu płatności w `ExternalRefundTransactions`.

## Poprawka

Wspólny `ExternalWorkLease.until` tworzy czas wygaśnięcia z dokładnością do mikrosekund **przed zapisem i przekazaniem workerowi**. Stosują go trzy miejsca tworzące blokady: zakup, uzgadnianie oraz zwrot. Porównanie identyfikatorów pozostaje dokładne, aby wynik starej operacji nie mógł zatwierdzić nowszego zadania. Czas trwania blokady pozostaje dwuminutowy; harmonogram sprawdzania zwrotów pozostaje dziesięciominutowy. Mailer używa osobnego identyfikatora UUID i nie wymaga tej zmiany.

## Weryfikacja lokalna

- Test jednostkowy przed poprawką odrzucił czas z częścią nanosekundową.
- Cztery testy PostgreSQL przed poprawką odtworzyły pomijanie zapisu wyceny, błędu uzgadniania oraz próby zwrotu płatności i zmianę czasu po zapisie.
- Po poprawce **31 testów przeszło bez pominięć**: `ExternalWorkLeaseTest`, `ExternalWorkLeasePostgresTest`, `ExternalCheckoutTest`, `ExternalRefundTest`, `ExternalRefundProjectionTest`, `ExternalRefundMailTest`.

Testy JDBC używały pustego lokalnego PostgreSQL 18 na `127.0.0.1:57685`, a zapytania `timestamp(6) with time zone` potwierdzały rzeczywistą konwersję sterownika i serwera. Dostęp JPA w tych testach jest zastąpiony kontrolowaną atrapą; testy nie stanowią pełnego uruchomienia WildFly. Nie wykonywały połączeń z TST, Biledo, TPay ani wysyłki maili.

## Kolejność wdrożenia

1. **Backend 2.0.20.39, branch `codex/biledo-integration`** — poprawka czasu blokady zadań zakupów i zwrotów dostawców zewnętrznych. WAR buduje i wdraża operator. Bez migracji, dodatkowej paczki WP i zmian Helpdesku.
2. Po potwierdzeniu wdrożenia sprawdzić istniejące zamówienie 785 i osobno przygotować wznowienie wyłącznie tego rekordu, jeśli nadal ma `WORK_INTERRUPTED`, pustą kwotę i numer dostawcy oraz brak płatności. Nie odblokowywać zbiorczo rekordów w `REVIEW` ani nie ponawiać nieznanych operacji dostawcy.

Operator potwierdził wdrożenie poprawki na TST. Ponowny odczyt przez Helpdesk potwierdził, że istniejące zamówienie 785 nadal oczekuje w `REVIEW / WORK_INTERRUPTED`. Przygotowanie wznowienia opisano w `2026-12-03-biledo-wznowienie-785.md`; nie wykonano go na serwerze. Odbiór rzeczywistego zakupu, przekierowanie do płatności i dostarczenie biletu pozostają do wykonania.
