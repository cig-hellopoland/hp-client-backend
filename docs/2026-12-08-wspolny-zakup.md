# Wspólny zakup HP — przygotowanie na TST, 2026-12-08

Przyjmujemy całą kwotę w HP, w jednej transakcji naszego konta TPay. Po podpisanym potwierdzeniu wpłaty realizujemy rezerwację HT i wysyłamy potwierdzenie opłacenia (`settle`/Biledo payoff) dla właściwych zamówień dostawców. Nie tworzymy płatności klienta w TPay Biledo ani osobnych transakcji dla części koszyka.

## Model i kolejność

1. `POST /market/purchases` przyjmuje dane wspólnego formularza HP, klucz ponowienia, zgodę i pozycje: `id` dla HT albo `ticketRef` dla dostawcy zewnętrznego. Dostawcę, termin i cenę weryfikuje backend; klient nie wybiera routingu przez nazwę dostawcy.
2. `shared_purchase` opisuje zakup i jedną płatność. Istniejące rekordy `orders` pozostają zamówieniami dostawców z `purchase_id`; `shared_purchase_part` przechowuje ich wartości i etapy realizacji. To powiązanie ewidencyjne, a nie dzielenie płatności.
3. Przed płatnością rezerwujemy HT i dostawców. Biledo oraz następni dostawcy korzystają z `ExternalTicketAdapter`. Dziecko wspólnego zakupu przechodzi do `AWAITING_PAYMENT` bez otwierania TPay.
4. Dopiero po potwierdzeniu wszystkich rezerwacji i okien czasowych tworzona jest jedna transakcja na sumę cen detalicznych HP. Przed tym zapisem zewnętrznym trwale zapisujemy `OPENING_PAYMENT`.
5. Callback `POST /market/purchases/{hash}/ackPayment` weryfikuje JWS, numer zakupu, numer transakcji, kwotę należną i wpłaconą, PLN oraz termin. `TRUE` wraca po zatwierdzeniu transakcji w bazie. Sam powrót przeglądarki z TPay nie realizuje biletów.
6. Potwierdzona wpłata uruchamia trwałe kolejki realizacji. HT otrzymuje potwierdzenie zakupu; Biledo payoff wykonuje istniejący adapter. Pozostali dostawcy korzystają z własnego adaptera. Przechowujemy wspólny identyfikator TPay, nie tworzymy kolejnych płatności.
7. Potwierdzenie HT wymaga otrzymania unikalnego numeru dla każdego biletu. Biledo wydaje własne bilety/kody, korzystające z istniejącej projekcji, dokumentu i kolejki mailowej HP. Maile dostawców mogą przyjść osobno.

`GET /market/purchases/{hash}` i dotychczasowe `GET /market/orders/status/{hash}` pokazują postęp. Nowy widok publiczny zawiera stan i części zakupu, bez danych kupującego i kodów biletów. Numer zakupu jest poufnym odnośnikiem do jego stanu.

Dotychczasowe koszyki wyłącznie HT nadal używają swojego endpointu, w tym obecnych promocji i biletów bezpłatnych. Stary endpoint pojedynczego zakupu zewnętrznego pozostaje dla otwartych/starszych wersji WP. Callback zamówienia składowego nie może samodzielnie potwierdzić wspólnego zakupu.

## Rezerwacje i konfiguracja

Do `/srv/hpl/tst/config/hpl-tst.config.properties` dodaję:

```properties
shared.checkout.paymentMinutes=20
shared.checkout.marginMinutes=10
```

Dla wspólnego koszyka zawierającego HT wymagane jest również:

```properties
shared.checkout.helloticketHoldMinutes=40
```

**Ostatnią wartość wpisuję dopiero po potwierdzeniu rzeczywistego czasu HT**, określanego w bazie HT przez `ticket.booked.timeToBuy` w minutach. Sam wpis w konfiguracji HP nie wydłuża rezerwacji HT. Ta zmiana nie ustawia ani nie migruje bazy HT. Bez jawnego, wystarczającego czasu HT backend odmawia przygotowania wspólnego koszyka z HT.

Przed otwarciem płatności każda rezerwacja musi trwać co najmniej do końca okna płatności plus `marginMinutes`. Czas liczony jest od faktycznej rezerwacji; przygotowanie kolejnych części zużywa część tego czasu. Rekomendowane 40 minut rezerwacji pozostawia zapas przy 20 minutach płatności i 10 minutach marginesu.

W Biledo używamy otrzymanego `Order.duedate`, a nie własnej deklaracji długości blokady. Publiczne OpenAPI sprawdzone 2026-12-08 nie dokumentuje ustawienia/wydłużenia TTL rezerwacji; `Cart.lifetime` jest wynikiem dostawcy. Jeśli rzeczywisty termin nie zapewnia wymaganego okna, zakup trafia do `REVIEW/RESERVATION_WINDOW_TOO_SHORT`, bez uruchomienia TPay. Czas 30–40 minut wymaga zapewnienia po stronie dostawcy.

Używamy istniejących danych `tpay.*` konta HP i istniejącej konfiguracji `biledo.*`. Sandbox dostawcy wymaga sandboxa TPay. Nie łączymy środowisk dostawców; adaptery używają nazw `sandbox` lub `production`. `base.url` musi być publicznym adresem HTTPS API; odbiór powiadomień oraz konfiguracja podpisów JWS muszą działać dla nowego endpointu. Nie pobieramy danych TPay dostawcy.

## Obsługa wyjątków i zwrotów

- Klucz ponowienia jest unikalny i powiązany z danymi oraz zalogowanym kontem. Ponowienie tego samego żądania zwraca ten sam zakup. Niepewna odpowiedź WP zachowuje klucz; przeglądarka przechowuje skrót danych, nie dane kupującego.
- Etapy zewnętrznych zapisów są zatwierdzane przed wywołaniem. Przerwanie pracy lub niejednoznaczny wynik tworzenia płatności/rezerwacji/potwierdzenia nie uruchamiają automatycznie kolejnej takiej operacji. Potrzebne jest uzgodnienie istniejącego stanu.
- Niedopłata, nadpłata, spóźniona wpłata i chargeback wymagają sprawdzenia. Przy chargeback zatrzymujemy realizację dzieci; unieważnienie już wydanych biletów w systemie dostawcy wymaga wyjaśnienia z operatorem.
- Częściowy błąd nie cofa automatycznie pozostałych biletów i nie zwraca automatycznie całej płatności. Każda część zachowuje stan, numer i wartość.
- Istniejący zwrot pojedynczego biletu Biledo w sandboxie odnosi się do wspólnej transakcji TPay i wartości tego biletu. Blokada zakupu serializuje zapisy zwrotów różnych dzieci; niepewna wypłata bez numeru zwrotu blokuje kolejne, a jeden numer zwrotu nie może zostać przypisany dwóm częściom. Harmonogram zwrotów i maili pozostaje co 10 minut.
- Kody rabatowe nie są jeszcze obsługiwane w koszyku zewnętrznym/mieszanym. WP i backend odmawiają ich zastosowania w tej ścieżce; istniejący kod można usunąć. Promocje koszyka wyłącznie HT działają dotychczasową ścieżką.

## Helpdesk

`GET /helpdesk/purchases/{hash}` pokazuje jedną wpłatę oraz zamówienia składowe. `POST /helpdesk/purchases/{hash}/refresh` uzgadnia wyłącznie zapisane stany po wyjaśnieniu problemów: nie rezerwuje ponownie, nie tworzy płatności ani nie wykonuje payoff. Sukces całego zakupu wymaga potwierdzonych lub zwróconych części i przyjętej wpłaty.

Dostęp do całego zakupu mają dotychczasowe role `root`, `admin`, `helpdesk_support`; konta nie wymagają nowych uprawnień. Raport sprzedaży zachowuje wiersze i kwoty zamówień dostawców. Numer wspólnego zakupu przekazujemy w raporcie wyłącznie powyższym rolom, aby partner nie otrzymał odnośnika ujawniającego części należące do innych partnerów.

## Wdrożenie przez użytkownika

1. **Baza HP TST:** po wcześniejszych migracjach Biledo wykonuję `add_shared_purchase.sql`, jako właściciel tabel `hellopoland_tst`. Migracja jest transakcyjna i można ją ponowić; istniejące zamówienia zachowują `purchase_id = NULL`.

```bash
sudo -u postgres psql -X -v ON_ERROR_STOP=1 -d hellopoland_tst -c 'SET ROLE hellopoland_tst' -f ~/tmp/add_shared_purchase.sql
```

2. **Backend 2.0.20.40:** uzupełniam konfigurację i wdrażam WAR. Wymaga tabel z punktu 1. Nie zmieniam sekretów ani whitelisty TPay w ramach tej zmiany.
3. **Helpdesk 1.6.18:** wdrażam podgląd wspólnego zakupu i numer zakupu w raporcie.
4. **WP `20261208-shared-purchase-r1`:** wdrażam dwa zmienione pliki po backendzie. Wybór Biledo dodaje bilet do zwykłego koszyka, a wspólny formularz wysyła nowy zakup.

Nie wdrożono zmian podczas implementacji. Przed odbiorem na TST potrzebne są: dostęp TPay sandbox z adresu serwera, sprawne JWS, aktualne oferty oraz potwierdzone czasy rezerwacji. Test rzeczywistego zakupu i payoff będzie osobnym działaniem po wdrożeniu; podczas prac lokalnych użyto wyłącznie atrap dostawców/płatności i lokalnego PostgreSQL.

## Weryfikacja lokalna

Testy JUnit obejmują przygotowanie mieszanego koszyka, kolejne adaptery, pojedynczą transakcję, idempotencję, walidację JWS/kwot/terminu, odtwarzanie etapów, częściowe wydanie, uzgodnienie statusu oraz serializację zwrotów. Lokalny PostgreSQL sprawdza ponawialność migracji, niezmienione zamówienia historyczne, unikalność kluczy, blokadę konkurencyjnego pracownika i dokładność znaczników czasu.

Testy WP sprawdzają wybór miejsc/regulaminów, wspólny payload i klucz, powrót/status, zachowanie nowych/zmienionych pozycji koszyka i promocje. Testy Helpdesku obejmują wspólną płatność, dowolnego dostawcę, szczegóły dzieci oraz raport. Nie jest to potwierdzenie działania wdrożonego TST.

Wynik końcowy: 48 testów backendu bez błędów i pominięć, 24 testy Helpdesku, pięć zestawów WP oraz sześć testów scalania instalatora. Te same zestawy WP przeszły dla skryptu wyjętego z gotowego archiwum. Kompilacja backendu przeszła także z odczytem metadanych Git.

Źródła backendu Biledo znajdują się w osobnym worktree `tmp/mixed-checkout/backend`, Helpdesk w `tmp/mixed-checkout/helpdesk`; bieżące checkouty develop zachowały wcześniejsze zmiany. Stary `git-commit-id-plugin` wymaga w linked worktree natywnego Git: do własnego polecenia Maven dodaję `-Dmaven.gitcommitid.nativegit=true`. Zweryfikowano `mvn -Dmaven.gitcommitid.nativegit=true -DskipTests compile`; WAR użytkownik buduje sam. W zwykłym checkoutcie dodatkowy parametr nie jest potrzebny.
