# Changelog — Hello Poland Backend

Każda zmiana numeru `<version>` w `pom.xml` wymaga dodania odpowiadającej jej sekcji
w tym pliku. Zmiany przygotowywane do następnego wydania zapisujemy w sekcji
`Unreleased`, a podczas podnoszenia wersji przenosimy je pod numer zgodny z POM-em.

## Unreleased


- Uzupełniono zwroty zewnętrznych biletów o kolejkę maili po zakończeniu zwrotu TPay, stan i świadome ponawianie wysyłki w Helpdesku. Próby SMTP są trwałe i nie ponawiają wypłaty; odpytywanie zwrotów oraz kolejka maili działają co 10 minut. Wymagana migracja `add_external_refund_delivery.sql` po `add_biledo_extended_sales.sql`; funkcja pozostaje w sandboxie.

- Dodano podpowiedzi istniejących partnerów, obiektów i ofert przed importem Biledo oraz ponowną walidację zatwierdzonej listy w transakcji. Równoczesne importy nie tworzą rekordu na podstawie nieaktualnego sprawdzenia; dostawca oferty i właściciel obiektu pozostają kontrolowani.

- Rozszerzono sandbox Biledo o limitowane pule, miejsca numerowane, blokady koszyka i wersjonowane akceptacje regulaminów. Import i zatwierdzenie wariantów pozostają ręczne.
- Dodano zwroty pojedynczych biletów zatwierdzane przez Biledo, częściowe zwroty TPay sandbox i uzgadnianie niejednoznacznych operacji bez powielania wypłat. Wymagana migracja `add_biledo_extended_sales.sql` po pięciu wcześniejszych migracjach Biledo.

- Dodano informacyjne zamknięcie sezonowe atrakcji i ofert: przełącznik, opcjonalne daty od/do oraz status aktywności liczony według czasu `Europe/Warsaw`, z uwzględnieniem dnia końcowego. Komunikat nie blokuje sprzedaży biletów.
- Dodano walidację dat, zachowanie pól zamknięcia przy synchronizacji ofert z Hello Ticket oraz zgodność z klientami, które jeszcze nie przesyłają tych pól.
- Podniesiono zależność `hellopoland-dto` do `1.3.19`. Przed uruchomieniem backendu należy wykonać migrację `src/main/resources/sql/add_seasonal_closure.sql` dla tabel `sight` i `sightevent`.
- Dodano testy dat zamknięcia sezonowego i zachowania tych danych podczas tworzenia oraz aktualizacji ofert.

- CSV ze Statystyk sprzedaży ma wspólny układ 12 kolumn od numeru zamówienia do statusu; Partner otrzymuje dokładnie te kolumny, a Helpdesk dodatkowo dotychczasowe pola administracyjne i prowizję na końcu.
- Dodano cenę brutto jednej sztuki po rabacie i jednoznaczne nagłówki liczby oraz wartości sprzedanych biletów; kwoty zapisujemy z dwoma miejscami po przecinku.
- CSV zapisujemy jako UTF-8 z BOM dla polskich znaków w Excelu; poprawiono literówki w nagłówkach użytkownika i telefonu.

- Raport CSV Partnera pomija ID i nazwę partnera, afiliację, telefon, platformę, zalogowanie oraz fakturę; Helpdesk zachowuje pełny zestaw kolumn.
- Raporty CSV pobierane ze Statystyk sprzedaży Partnera i Helpdesku rozpoznają promocję przy konkretnej pozycji na podstawie rabatu lub powiązania z kodem promocyjnym, także dla biletów z ceną promocyjną bez rabatu i zamówień anulowanych.

- Eksport CSV sprzedaży Partnera i Helpdesku zawiera polski status zamówienia przy każdej pozycji biletu, również dla anulowanych zamówień.

- Raport ostatniej sprzedaży Helpdesku zwraca wartość całego zamówienia po rabatach.

- Raport ostatniej sprzedaży Helpdesku zwraca nazwę biletu i liczbę biletów z pozycji zamówienia.

## 2.0.20.53 — 2026-12-14

- Dodałem wyszukiwanie i ponowną wysyłkę po ID zamówienia dostawcy z raportu Helpdesku. Wspólny zakup ograniczam do wskazanego zamówienia. Jeśli identyfikator pasuje do kilku zamówień, blokuję wysyłkę do czasu wyboru jednoznacznego numeru.

## 2.0.20.52 — 2026-12-14

- Dodałem podgląd zamówień po numerze HP, numerze lub tytule transakcji TPay, identyfikatorze zakupu HP i dotychczasowym identyfikatorze zamówienia. Przed wysyłką ponownie sprawdzam zakres dostępu, dopasowanie i stan wybranej części zakupu.

## 2.0.20.51 — 2026-12-14

- Podłączyłem obie akcje w „Ostatniej sprzedaży” Helpdesku do wysyłki wystawionych biletów zewnętrznych. Kopię na wskazany adres wysyłam bez zmiany danych kupującego i statusu jego dostawy. Zachowałem osobną obsługę HelloTicket i uprawnienia do biletów Biledo.

## 2.0.20.50 — 2026-12-14

- Dodałem do wiadomości z biletami zewnętrznymi karty z kodami QR, terminem, ceną, numerem transakcji i miejscem, jeśli jest przypisane. Przy ponowieniu z Helpdesku pokazuję tylko aktywne bilety. Zachowałem prywatny link do wydruku i tekstową wersję wiadomości.

## 2.0.20.49 — 2026-12-14

- Zastąpiłem ponowny zakup w HelloTicket przy starcie HP kontrolą numerów biletów zapisanych w HP. Dla potwierdzonych zamówień HT poza wspólnym zakupem z ostatnich pięciu godzin zgłaszam w logu identyfikatory wymagające sprawdzenia. Zachowałem wysyłkę biletów zewnętrznych z wersji 2.0.20.48.

## 2.0.20.48 — 2026-12-14

- Dla wystawionych biletów zewnętrznych i ich ponownej wysyłki z Helpdesku zachowałem kupującego jako odbiorcę. Skonfigurowaną skrzynkę testową dodaję jako ukrytą kopię. Pozostałe wiadomości, w tym powiadomienia o zwrotach, nadal podlegają przekierowaniu.

## 2.0.20.47 — 2026-12-13

- Skróciłem oczekiwanie na obsługę rezerwacji i otwarcie płatności. Dodałem pomiary czasu etapów i osobny powód TPAY_OAUTH_FAILED przed utworzeniem transakcji. Zachowałem blokady i brak automatycznego ponowienia niepewnych płatności.

## 2.0.20.46 — 2026-12-13

- Dostosowałem termin płatności HP do rezerwacji Biledo i części koszyka mieszanego. Domyślny zapas Biledo w sandboxie to 3 minuty. Przed otwarciem Tpay ponownie sprawdzam wszystkie rezerwacje i wymagam minimum 3 minut na płatność. Wcześniejszego terminu nie wydłużam. Bez migracji i bez zmian w sprzedaży przez sam HelloTicket.

## 2.0.20.45 — 2026-12-13

- Dodałem jawne uprawnienia EJB dla rozpoczęcia, ponownego odczytu i statusu wspólnego zakupu oraz obsługi powiadomienia po weryfikacji podpisu Tpay. Zadanie w tle korzysta z osobnej roli technicznej `purchase_worker`. Zachowałem wymagane role Helpdesku przy ręcznym odświeżaniu.

## 2.0.20.44 — 2026-12-13

- Dodałem postęp odczytu terminów i czas jego aktualizacji do istniejącej kolejki. Przy ponowieniu zeruję liczniki.
- W imporcie okresowym Biledo odczytuję równolegle do trzech wejść w sandboxie, zachowując kolejność wyników i pojedynczy odczyt zasobów wspólnych. Przy HTTP 429 przerywam przebieg przed zapisem. Nie zmieniam schematu bazy.

## 2.0.20.43 — 2026-12-13

- Dodałem import ofert na okres dla powiązanego obiektu Biledo, grupowanie cen, kolejkę i harmonogram. Wymaga wcześniejszej migracji `add_biledo_period_import.sql`.

## 2.0.20.42 — 2026-12-13

- Przeniosłem z develop regułę wyszukiwarki dla kategorii 10. Polecana oferta musi spełniać również co najmniej jeden wybrany temat. Dodałem testy dla samej flagi, zwykłych kategorii i ich połączenia. Bez zmian bazy.

## 2.0.20.41 — 2026-12-09

- Dostosowano raporty sprzedaży Helpdesku, eksporty CSV i metadane API partnera do zakupów nadrzędnych oraz historycznych zamówień. Stały klucz pozwala policzyć jeden zakup niezależnie od liczby zamówień dostawców; kwoty pochodzą ze snapshotów `shared_purchase` i `shared_purchase_part`.
- Rozdzielono wartość pozycji, wartość zamówienia dostawcy i zarejestrowaną wpłatę za cały zakup. Kwoty zakupu i wpłaty w eksporcie serwerowym pojawiają się raz na zakup; brak historycznej kwoty wpłaty jest jawny. Ograniczony raport nie ujawnia kwot innych partnerów ani odnośnika do całego koszyka.
- Raport okresowy przypisuje części do daty utworzenia zakupu nadrzędnego i zachowuje daty wejścia w raporcie dnia wydarzenia. Bez nowej migracji; wymagana wcześniejsza `add_shared_purchase.sql`. Szczegóły: `docs/2026-12-09-raporty-wspolnego-zakupu.md`.

## 2.0.20.40 — 2026-12-08

- Dodano wspólny zakup HP: jedna transakcja TPay na całość koszyka, a po zweryfikowanej wpłacie realizacja rezerwacji HT oraz dostawców zewnętrznych przez ich adaptery. Zamówienia składowe przechowują wartość biletów, bez osobnych płatności.
- Dodano trwałe etapy pracy, powiązanie klucza ponowienia z danymi i kontem, kontrolę kwoty, terminu i podpisu callbacku oraz podgląd realizacji w Helpdesku. Niepewne operacje wymagają wyjaśnienia, bez ponownego obciążenia klienta.
- Dodano migrację `add_shared_purchase.sql`, czas płatności i zapas rezerwacji oraz serializację zwrotów części zakupu korzystających z tej samej transakcji TPay. Usunięto logowanie treści żądań i odpowiedzi transakcji TPay. Szczegóły: `docs/2026-12-08-wspolny-zakup.md`.

## 2.0.20.39 — 2026-12-03

- Ujednolicono dokładność identyfikatora czasowego blokady zadań zakupów i zwrotów z dokładnością PostgreSQL do mikrosekund. Wyniki etapów zachowują zgodność po ponownym odczycie bazy; zapobiega to pomijaniu zapisu wyceny lub wyniku operacji i późniejszemu `WORK_INTERRUPTED`.
- Poprawka obejmuje zakupy, ręczne uzgadnianie wydania biletów oraz zwroty wszystkich dostawców zewnętrznych. Zachowano odrzucanie wyników starej blokady i ochronę przed ponowieniem zwrotu płatności. Bez migracji i automatycznego odblokowywania zamówień w `REVIEW`.
- Dodano testy precyzji oraz rzeczywistego odczytu JDBC z lokalnego PostgreSQL: zapis wyceny, obsługa błędu, uzgadnianie i zapis próby zwrotu płatności.

## 2.0.20.38 — 2026-12-03

- Poprawiono sortowanie publicznego katalogu obiektów po filtrowaniu uprawnień: sortowana jest lokalna kopia zamiast niemodyfikowalnej listy. Obsługuje także puste wyniki.
- Poprawiono uzupełnianie personalizowanych propozycji po odfiltrowaniu niedostępnych ofert, także gdy wynik jest pustą niemodyfikowalną listą. Oba przypadki powodowały `UnsupportedOperationException` i HTTP 500. Bez zmiany reguł dostępu, dostępności ani dodatkowych migracji.

## 2.0.20.37 — 2026-11-30

- Rozszerzono raport ostatniej sprzedaży Helpdesku o słownik i filtr dostawców, środowisko, zakupy z wydanymi biletami oraz zapisane identyfikatory i stany realizacji. Źródłem jest zakup, a nie obecne przypisanie oferty; dotychczasowy zakres uprawnień pozostaje zachowany.
- Osobno udostępniono wartość pozycji HP, kwotę B2B przed zwrotami, liczby wydanych/anulowanych biletów i zakończone zwroty płatności. Bez kodów biletów, nowej migracji i zmian starszych eksportów CSV ze Statystyk sprzedaży.

## 2.0.20.36 — 2026-11-30

- Listy partnerów, obiektów i wydarzeń Biledo zawierają zapisane powiązania HP, odczytywane zbiorczo dla strony i rozdzielane według dostawcy, środowiska, partnera i obiektu. Obejmuje to oferty bez terminów oraz starsze powiązania wariantów.
- Nieaktywne, zablokowane, niejednoznaczne lub niezgodne powiązania są oznaczane do sprawdzenia zamiast pokazywać rekord jako niepołączony. Bez nowej migracji, z wykorzystaniem powiązań ofert z 2.0.20.35.

## 2.0.20.35 — 2026-11-30

- Dodano trwałe powiązanie wydarzenia dostawcy z ofertą HP, również bez terminów i wariantów; import pojedynczy i zbiorczy korzystają z tej samej tożsamości. Nowa migracja `add_external_offer_catalog_links.sql` przenosi obecne powiązania i odrzuca niejednoznaczne dane.
- Dodano zapis/powiązanie oferty roboczej Biledo niezależnie od wariantu oraz identyfikatory źródłowe w odczycie wariantów, aby uzupełnianie zachowywało istniejące ceny i ustawienia. Oznaczenia dostawcy uwzględniają oferty bez wariantów.

## 2.0.20.34 — 2026-11-30

- Blokada tworzenia pul HelloTicket dla ofert dostawców zewnętrznych przed wywołaniem HT; czytelny komunikat kieruje operatora do integracji. Brak powiązania HT także jest wykrywany lokalnie.
- Jawne uprawnienia odziedziczonych metod `SightEventService`, w tym `getPortal` używanego przez zadanie dostępności HT. Nie zmieniono ograniczenia importu do root/admin ani uprawnień API.

## 2.0.20.33 — 2026-11-30

- Publiczny katalog ofert, lista ofert obiektu i wyszukiwarka rozdzielają dostępność HT od dostawców zewnętrznych. Oferta zewnętrzna nie wymaga puli HT: korzysta z włączonych, przyszłych, aktualnie potwierdzonych wariantów właściwego dostawcy i ich ceny detalicznej. Zachowano dotychczasowe reguły HT i ręczną publikację.
- Import nowych obiektów i ofert przenosi dostępny opis Biledo oraz zachowuje dotychczasowe mapowanie adresu obiektu. Nie nadpisuje treści podpinanych istniejących rekordów HP. Opisy dostawcy są traktowane jako tekst, zabezpieczane przed wykonaniem HTML i sprawdzane względem limitu HP.

## 2.0.20.32 — 2026-11-30

- Zawężono podpowiedzi oraz ręczne wyszukiwanie obiektów przy imporcie katalogu dostawcy do obiektów wcześniej powiązanego partnera HP. Filtrowanie odbywa się przed limitem wyników; obiekty innych partnerów nie wypełniają listy.
- Niezgodne, wcześniej zapisane powiązanie obiektu blokuje import z wyjaśnieniem, zamiast pozorować pustą listę i możliwość utworzenia nowego rekordu. Nadal sprawdzamy właściciela przy zapisie. Bez migracji i zmiany API.

## 2.0.20.31 — 2026-11-30

- Przywrócono jawne domyślne uprawnienia wywołań wewnętrznego `SightEventService` przez `@PermitAll` na klasie. Dodane dla importu Biledo `@RolesAllowed` na jednej metodzie powodowało w WildFly 34 domyślną blokadę pozostałych metod, w tym listy ofert. Import nadal wymaga root/admin, a endpointy Helpdesku i partnera zachowują własne ograniczenia ról i zakresu. Wymaga tylko ponownego wdrożenia backendu.
- Dodano regresję kontraktu uprawnień serwisu: odczyt oferty/listy, publiczny market, API partnera, API Helpdesku i zastrzeżenie importu dla administratorów.

## 2.0.20.30 — 2026-11-30

- Dodano zbiorczy odczyt powiązań systemów biletowych dla partnerów i obiektów oraz dostawcy biletów dla ofert w Helpdesku. Nazwy pochodzą ze słownika `ticket_provider`; odczyt zachowuje zakres dostępu operatora i rozróżnia środowiska. Nie wymaga nowej migracji.

## 2.0.20.29 — 2026-11-30

- Dodano konfigurację katalogu i zakupów Biledo w podpiętym pliku `local.runtime.properties`: `biledo.environment`, `biledo.clientUuid`, `biledo.clientKey`, `biledo.enableSandboxCheckout`. Wpisy mają pierwszeństwo przed dotychczasowymi zmiennymi środowiskowymi, a UUID i klucz są maskowane w logach konfiguracji. Zmiana nie wymaga migracji ani modyfikacji polecenia uruchamiającego kontener; wymaga nowego WAR-a i restartu backendu.
- Dodano testy ładowania pliku przy pierwszym użyciu Biledo w osobnym JVM, wyboru źródła konfiguracji, przełącznika sprzedaży sandbox i maskowania danych dostępowych.

## 2.0.20.28 — 2026-11-20

- Poprawiono odczyt terminów promocji ze strefą czasową oraz zwracanie ich w UTC. Komunikaty o ważności kodu podają godziny według czasu polskiego.

## 2.0.20.27 — 2026-11-12

- Dodano osobny zapis masowego wyłączenia flagi „Eksport do Google”. Backend sprawdza dostęp do oferty i zapisuje flagę bez walidacji publikacji oraz biletów.

## 2.0.20.26 — 2026-11-12

- Backend HP zapisuje i zwraca flagę „Eksport do Google” oferty. Nowe oferty mają domyślnie `false`, a aktualizacje bez pola zachowują poprzednią wartość. Flaga jest przechowywana w HP.
- Podniesiono zależność `hellopoland-dto` do `1.3.20`. Migracja `src/main/resources/sql/add_google_export_enabled.sql` jest potrzebna w bazach bez kolumny `sightevent.google_export_enabled`.
- Naprawiono zapis partnera w obecnym Helpdesku przy rozbieżności między e-mailem karty a loginem: gdy nie ma dopasowania po poprzednim adresie, synchronizacja korzysta z jedynego nieusuniętego konta tego partnera z rolą `PARTNER`. Niejednoznaczny wybór i zajęty adres są odrzucane czytelnym komunikatem.

## 2.0.20.24 — 2026-09-30

### Naprawiono

- Poprawiono składnię HQL pobierania promowanych ofert w Helpdesku; błąd
  parsera Hibernate blokował odświeżanie listy i przyciski zarządzania promocjami.
- Dodano testy rzeczywistego parsera Hibernate dla zapytania listy promowanych
  ofert, również z ograniczeniem dostępu do partnerów, oraz kontrolę wiązania parametrów.

## 2.0.20.23 — 2026-09-30

### Naprawiono

- Dodawanie promowanej oferty dopisuje ją na końcu listy, bez zastępowania
  innej oferty; backend odrzuca dziewiątą pozycję i bezpiecznie obsługuje ponowienie dodania.
- Kolejność całej listy jest zapisywana w jednej transakcji, z zachowaniem
  unikalności pozycji i blokadą równoczesnych zmian; nieaktualna lista jest odrzucana.
- Usunięcie promocji porządkuje pozostałe pozycje, a stary endpoint pozycji
  przesuwa ofertę zamiast usuwać promocję innej oferty.
- Osobna lista promowanych ofert w Helpdesku uwzględnia również nieaktywne
  oferty i zachowuje dotychczasowe ograniczenia dostępu użytkownika.

### Dodano

- Endpointy dodawania promocji, odczytu listy promowanych ofert i zbiorczego
  zapisu kolejności oraz testy zachowania listy, limitu ośmiu i nieprawidłowych zmian.

## 2.0.20.22 — 2026-09-28

### Zmieniono

- Rozszerzono zakres pozycji promowanych ofert w Helpdesku z 1–3 do 1–8;
  wartości spoza zakresu są odrzucane.
- Endpoint portalu `/market/sight-events/promoted` zwraca do ośmiu ofert
  w kolejności ustalonej w Helpdesku.

### Dodano

- Trzy testy regresyjne akceptacji pozycji 1–8, odrzucania nieprawidłowych
  pozycji oraz zakresu i kolejności ofert pobieranych przez portal.

## 2.0.20.21 — 2026-09-16

### Naprawiono

- Przywrócono obsługę `tr_status` udanej płatności Tpay niezależnie od wielkości liter:
  sandboxowe `TRUE` jest akceptowane tak samo jak `true`, zamiast pozostawiać zamówienie
  w statusie `NEW`; ta sama interpretacja jest używana podczas walidacji i potwierdzania.

### Dodano

- Test regresyjny powiadomienia z `tr_status=TRUE` oraz ponowień ze zmienioną wielkością
  liter, sprawdzający odpowiedź `TRUE` i jednokrotne potwierdzenie zamówienia.

## 2.0.20.20 — 2026-09-15

### Dodano

- Tymczasowy log diagnostyczny powiadomień Tpay do testów na TST: po poprawnej
  weryfikacji JWS zapisuje `orderHash`, `tr_crc`, `tr_status` i `tr_id` jako JSON,
  bez pełnej treści powiadomienia i danych płatnika; reguły walidacji pozostają bez zmian.

## 2.0.20.19 — 2026-09-15

### Naprawiono

- Zmiana loginu partnera w HelpDesku i zmiany hasła użytkownika wysyłają nowe dane
  na login użytkownika, z kopią DW na `mail.partner.credentials.recipient`.
- Powiadomienia obejmują zmianę własnego hasła, zmianę przez HelpDesk lub panel
  partnera oraz zatwierdzony reset hasła przez link.
- Przekierowanie poczty na TST obejmuje również kopię DW i usuwa duplikat odbiorcy.
- Błąd SMTP podczas powiadamiania o zmianie danych jest zgłaszany użytkownikowi;
  treść wiadomości z hasłem nie trafia do logu przy wyłączonym SMTP.

### Dodano

- 17 testów regresyjnych zmian danych logowania, odbiorców wiadomości,
  kopii DW, przekierowania na TST i błędów wysyłki.

## 2.0.20.18 — 2026-09-14

### Naprawiono

- Ujednolicono i poprawiono polskie komunikaty błędów zwracane podczas dodawania partnera.
- Komunikat błędu wysyłki danych dostępowych informuje, że partner nie został utworzony.
- Endpoint powiadomień Tpay `ackPayment` zwraca teraz `200`, `text/plain` i dokładnie
  `TRUE` dopiero po poprawnym zakończeniu transakcji bazodanowej; odrzucone powiadomienia
  i błędy przetwarzania zwracają `500` i `FALSE`.
- Ponowienia płatności dla zamówienia `CONFIRMED` nie uruchamiają ponownie potwierdzania
  w systemie biletowym; blokada rekordu i ponowny odczyt statusu zabezpieczają równoczesne powiadomienia.
- Przed obsługą powiadomienia sprawdzane są podpis JWS, zgodność `tr_crc` z zamówieniem,
  zgodność `tr_id` z zapisaną transakcją oraz obsługiwany status płatności.

### Dodano

- 14 testów regresyjnych powiadomień Tpay obejmujących odpowiedzi HTTP, ponowienia,
  walidację oraz błędy systemu biletowego i bazy danych.

## 2.0.20.17 — 2026-09-02

### Dodano

- Opcjonalne globalne przekierowanie wiadomości przez `mail.redirect.all.to`, używane na TST.
- Konfigurowalny techniczny odbiorca danych dostępowych partnerów w
  `mail.partner.credentials.recipient`.

### Zmieniono

- Wiadomości z wygenerowanymi i resetowanymi hasłami partnerów trafiają do skrzynki
  technicznej, bez zmiany właściwego loginu partnera.
- Domyślne techniczne adresy pocztowe wskazują skrzynki w domenie `hello-poland.pl`.

## 2.0.20.16 — 2026-09-01

### Zmieniono

- Dane raportu „Ostatnia sprzedaż” zwracają cenę kupionego biletu zamiast danych partnera.

### Naprawiono

- Pobieranie raportu sprzedaży CSV, które kończyło się błędem `401 Unauthorized` z powodu
  ponownej autoryzacji wywołania w warstwie EJB.
- Generowanie raportu sprzedaży dla starszych promocji bez określonego udziału Hello Poland
  w finansowaniu rabatu.

## 2.0.20.15 — 2026-08-30

### Dodano

- Synchronizację nazwy i adresu e-mail partnera z Hello Poland do Hello Ticket.
- Synchronizację loginu głównego konta partnera w HP i HT podczas edycji danych partnera.
- Obsługę daty ważności biletów wydawanych w kampanii promocyjnej (`ticketValidTo`).
- Rozpoznawanie zamówień pochodzących z widgetu i właściwy adres powrotu z płatności TPay.

### Zmieniono

- Walidację kodów promocyjnych z uwzględnieniem dat biletów w koszyku oraz czytelniejszymi
  komunikatami o niespełnionych warunkach promocji.
- Walidację dat i konfiguracji cyklicznych pul biletowych oraz komunikaty zwracane do HelpDesku.
- Komunikaty błędów rezerwacji biletów zwracane użytkownikowi.

### Naprawiono

- Rozjazd adresu powiadomień partnera pomiędzy bazami HP i HT po zmianie loginu partnera.
- Wybór głównego konta partnera, gdy partner posiada więcej niż jednego użytkownika z rolą `PARTNER`.
- Jednoczesne filtrowanie wydarzeń po kategoriach i tagach dzięki rozdzieleniu nazw parametrów zapytania.
