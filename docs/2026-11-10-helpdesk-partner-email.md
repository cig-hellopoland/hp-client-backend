# Zapis partnera przy rozbieżności e-maila i loginu

Zmiana z 10.11.2026 dotyczy obecnego Helpdesku i kodu `hp-client-backend`. Status: zaimplementowana i sprawdzona lokalnie, bez paczki i wdrożenia. Wersja POM pozostaje `2.0.20.24`; wpis jest w sekcji `Unreleased` changeloga.

## Problem

Zapis karty partnera zawsze synchronizuje jej e-mail z kontem HP i z HT. Wcześniej wymagał konta z rolą `PARTNER` przypisanego do partnera i mającego poprzedni e-mail karty. Historyczna rozbieżność adresów blokowała zapis całego formularza, również przy zmianie adresu siedziby.

Dla Funzeum partner HP 327 (HT 227) miał e-mail `funzeum@coigdzie.eu`, a jego nieusunięte i niezablokowane konto 350 z rolami `PARTNER, USHER` miało login `funzeum@hello-poland.pl`.

## Zmiana

`UserService.synchronizePartnerEmail` pobiera wyłącznie nieusunięte konta przypisane do konkretnego partnera z rolą `PARTNER`. Wybiera jedno konto zgodne z poprzednim e-mailem, ignorując wielkość liter i skrajne spacje. Jeśli takiego dopasowania nie ma, dopuszcza wybór jedynego kandydata. Brak konta lub niejednoznaczność kończy się czytelnym błędem.

Przed ustawieniem loginu metoda sprawdza, czy nowy znormalizowany adres nie należy do innego konta HP, również usuniętego, ponieważ pole `users.email` ma ograniczenie unikalności. Własne konto nie powoduje kolizji. Metoda nie zmienia hasła, ról, statusu ani przypisania konta do partnera.

`HellopolandService.synchronizePartnerWithHpt` korzysta z tej metody i wykonuje `flush` HP przed wywołaniem istniejącej synchronizacji HT. Do HT przekazuje dotychczasową strukturę: ID HT, nazwę i znormalizowany e-mail. Przy braku powiązania HT poprawia tylko dane HP. Wyjątki HT nadal docierają do transakcji wywołującej; dotychczasowy wyjątek aplikacyjny wymusza rollback HP. Nie dodano rozproszonej transakcji HP/HT.

Ścisła metoda `findPartnerUserByEmailAndRole` używana przy resecie danych dostępowych oraz uprawnienia API pozostają bez zmian. Uzupełniająca poprawka frontendu obecnego Helpdesku usuwa dodatkowy reset hasła po zapisie nowego adresu; opisano ją w `hp-client-helpdesk-web/docs/2026-11-10-partner-email-single-save.md` w workspace HelloPoland. Poprawka backendu nie jest przeniesiona do oddzielnego projektu nowego Helpdesku `hp-client-backend_poc`.

## Sprawdzenie

Polecenie uruchomione z `hp-client-backend` na JDK 21:

```powershell
mvn -o -Pprod -Dtest=PartnerEmailSynchronizationTest,PasswordChangeNotificationsTest test
```

Wynik: **22 testy, 0 błędów, 0 niepowodzeń**. Nowe 11 testów obejmuje rozbieżność Funzeum przy zmianie e-maila i przy zapisie innych danych firmy, wybór po starym adresie spośród wielu kont, niejednoznaczność, brak konta, zajęty login, własny niezmieniony login, brak HT, pusty nowy adres i propagację błędu HT. Testy korzystają z atrap wyników bazy i klienta HTTP oraz parsera HQL Hibernate; nie wykonują zapisu w produkcyjnej bazie ani wywołań rzeczywistego HT. Pozostałe 11 sprawdza dotychczasową obsługę zmian haseł i powiadomień.

## Moduły do wdrożenia

1. **HP Backend (`hp-client-backend`)** — naprawia wybór głównego konta partnera i waliduje zajęty adres podczas zapisu karty w obecnym Helpdesku.
2. **Helpdesk (`hp-client-helpdesk-web`)** — wysyła nowy e-mail w zwykłym zapisie, bez dodatkowego resetu hasła; wymaga przebudowania frontendu. Jeśli backend z pierwszego punktu jest już wdrożony, wystarczy wdrożyć frontend.

HT i WordPress nie wymagają zmian. Nie ma migracji bazy. Po wdrożeniu nie trzeba wykonywać wcześniejszego obejścia `naprawa-funzeum.sql`; należy odświeżyć formularz Funzeum i zapisać właściwe dane przez Helpdesk. Wynik zapisu i synchronizację HP/HT trzeba potwierdzić po wdrożeniu. Pakowanie oraz wdrożenie wykonuje użytkownik.
