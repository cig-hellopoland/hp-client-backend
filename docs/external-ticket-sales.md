# Oferty i zamówienia dostawców zewnętrznych

Wybór ścieżki opiera się na kodzie z `ticket_provider`. `HELLOTICKET` zachowuje swój bieżący checkout. Pozostałe kody działają przez `ExternalTicketAdapter`. Adapter zgłasza swój kod jako bean CDI. Słownik, checkout i rejestr biletów obsługują dowolny taki kod. Brak adaptera blokuje zakup. Partner i obiekt pozostają rekordami HP, pod którymi mogą działać oferty z różnych systemów.

## Synchronizacja

Import katalogu i decyzja o publikacji należą wyłącznie do operatora. Nie ma zadania zakładającego partnerów, obiekty, oferty ani nowe terminy z Biledo. Harmonogram poniżej sprawdza dostępność już ręcznie zapisanych wariantów; nie importuje katalogu i nie włącza sprzedaży.

Zadanie HT pobiera wyłącznie oferty oznaczone `HELLOTICKET` i sprawdza ten sam kod w zapisie dostępności. Odczyt kalendarza i pul HT także pomija pozostałe oferty.

Zadanie dostawców zewnętrznych sprawdza aktywne warianty w `external_ticket_option` u adaptera odpowiadającego ofercie. Aktualizuje dostępność tylko dla tej oferty i tego kodu. Brak aktualnego wariantu, konfiguracji lub odpowiedzi wymaganej do sprzedaży powoduje niedostępność. Wynik odczytu starszy niż 10 minut wymaga odświeżenia przed pokazaniem wariantu i rozpoczęciem zakupu. Harmonogram odczytu działa co 5 minut. Termin, miejsce i wariant pozostają referencjami dostawcy, a cena detaliczna jest wartością HP w groszach.

## Checkout i bilety

### Zapis oferty roboczej w Helpdesku

Administrator używa `POST /v1/helpdesk/integrations/biledo/drafts` z identyfikatorem obiektu HP, UUID partnera, wydarzenia, terminu i wariantu Biledo oraz nazwą oferty i ceną detaliczną w groszach. Dla wielu grup wybiera `placeGroup`, dla puli nienumerowanej także `place`. Backend odczytuje termin, cennik, strukturę miejsc i wymagane regulaminy. Obsługuje pule bez limitu, pule limitowane i grupy miejsc numerowanych. Dla pul limitowanych i numerowanych grupa pochodzi z aktualnego `/term/{uuid}/place`. Oferta powstaje w HP pod istniejącym obiektem i jego partnerem. Ma status nieopublikowanej, a wariant zaczyna z wyłączoną sprzedażą.

Utworzenie nowej oferty wymaga `reviewToken` po sprawdzeniu istniejących ofert HP. Podobne oferty pokazujemy do oceny operatora; oferta innego dostawcy nie może zostać przełączona na Biledo przez import. Wskazanie istniejącego `offerId` nadal wymaga zgodnego dostawcy, obiektu i źródła. Szczegóły wyszukiwania i ochrony przed równoczesnym importem opisuje `biledo-catalog.md`.

Ponowny zapis identycznego wariantu zwraca wcześniej nadaną referencję. Kolejny termin tego samego wydarzenia i miejsca można ręcznie dodać do tej samej oferty, również już opublikowanej; nowy wariant nadal ma wyłączoną sprzedaż. Zmiana zasad limitowania przy ponownym imporcie wyłącza wariant do ponownego zatwierdzenia. Istniejąca oferta wybrana do powiązania musi mieć tego samego dostawcę i obiekt. W zakładce integracji można utworzyć lub przypiąć partnera i obiekt, wczytać zapisane warianty, edytować ceny, włączać warianty oraz sprawdzać wynik synchronizacji. Publikacja oferty wymaga opublikowanego obiektu i co najmniej jednego włączonego, przyszłego wariantu. Katalog publiczny pokazuje warianty po potwierdzeniu dostępności przez synchronizację.

### API sprzedażowe

Ścieżki pilotażu są względne wobec `/v1/market`:

- `GET /sight-events/{id}/external-ticket-options` zwraca `ticketRef`, `provider`, `entryAt`, `name`, `priceMinor` i `numbered`.
- `GET /orders/external-options/{ticketRef}` zwraca aktualne `minimumQuantity`, `maximumQuantity`, listę miejsc `seats` oraz regulaminów `regulations` z referencją i skrótem wersji.
- `POST /orders/external` przyjmuje jeden wariant z polami `ticketRef`, `requestKey` (UUID do ponowienia żądania), `quantity`, `priceMinor`, `acceptsTerms` i `details` z danymi kupującego. Dodatkowo `selectedPlaces` wskazuje wybrane miejsca, a `acceptedRegulations` mapuje UUID regulaminów na zaakceptowane skróty wersji. Odpowiedź HTTP 202 zawiera `orderHash` i `checkoutStatus`.
- `GET /orders/external/{hash}` zwraca stan realizacji i udostępnia `redirectUrl`, gdy rezerwacja pozwala rozpocząć płatność.
- TPay przesyła podpisane powiadomienie na istniejący adres `POST /orders/{hash}/ackPayment`. Backend weryfikuje transakcję, kwotę oczekiwaną i wpłaconą oraz PLN, jeśli powiadomienie podaje walutę. [Dokumentacja powiadomień TPay](https://docs-api.tpay.com/pl/webhooks/)

Zapisujemy dostawcę i referencje na zamówieniu przed rezerwacją. Kolejka zapisuje etapy wyceny, rezerwacji, płatności, rozliczenia u dostawcy i pobrania biletów. Przy niejednoznacznym wyniku zlecenia, wygaśnięciu rezerwacji po wpłacie lub innej wpłaconej kwocie zamówienie trafia do `REVIEW`. System nie ponawia automatycznie zakupu, który mógł się już wykonać. Ponowienie powiadomienia o tej samej wpłacie korzysta z istniejącego stanu.

Gotowy bilet jest zapisany pod kluczem dostawca, środowisko i identyfikator biletu. Kod wejścia przechowujemy jako tekst. Po zapisaniu kompletu rejestr wystawia tę samą wartość w istniejącym widoku „Moje bilety”. Status HP zmienia się na potwierdzony po zapisie biletów. Kupujący dostaje e-mailem prywatny adres dokumentu do wydruku z kodem QR. Działa on dla zakupu gościa. Helpdesk pokazuje stan realizacji i wysyłki, a kopię wysyła na adres podany w zamówieniu. Adres biletu pozostaje identyczny przy ponownej wysyłce. Po zweryfikowanym powiadomieniu TPay o chargebacku zamówienie trafia do weryfikacji, a adres dokumentu przestaje otwierać bilet.

### Miejsca, limity i regulaminy

Jeden zakup obejmuje jeden termin, wariant cennika i grupę/pulę, maksymalnie 20 biletów. Miejsca numerowane wybieramy z listy opisanej sektorem, rzędem i numerem; graficzny plan SVG i koszyk z kilkoma wariantami nie należą do tego zakresu. Wybór i opisy miejsc zapisujemy przed rezerwacją. Rejestracja sprawdza komplet i zgodność zwróconych miejsc. Dokument i „Moje bilety” pokazują zapamiętane oznaczenia przy oryginalnych kodach Biledo.

Backend sprawdza limity cennika i bieżącą dostępność. Zapisuje identyfikatory oraz wersje zaakceptowanych regulaminów, czas akceptacji, tekst i adres PDF. Zmiana wersji blokuje zakup do ponownej akceptacji. Tekst dostawcy wyświetlamy bez wykonywania HTML. Dla limitowanych pul i miejsc numerowanych najpierw blokujemy miejsca przez `/cart/unnumbered` lub `/cart/numbered`, sprawdzamy koszyk i przekazujemy jego UUID w zamówieniu. UUID koszyka jest utrwalonym `requestKey`. Błąd blokady przed wysłaniem zamówienia wywołuje zwolnienie koszyka. Po niejednoznacznej odpowiedzi `PUT /order` nie zwalniamy go i nie ponawiamy zakupu; wymaga uzgodnienia, a blokada ma własny czas wygaśnięcia.

### Zwroty zlecane przez operatora — tylko sandbox

- `GET /v1/helpdesk/integrations/external/orders/{hash}/tickets` pokazuje bilety i stan ich zwrotów.
- `POST /.../{hash}/tickets/{ticketRef}/refund` przyjmuje `note`. Zapisuje jedno zlecenie na bilet, autora i detaliczną kwotę zwrotu. Ponowienie zwraca to samo zlecenie.
- Kolejka zgłasza zwrot biletu w Biledo i oczekuje na `refund_confirmed`. Samo HTTP 200 oznacza zgłoszenie. Zgodnie z API Biledo zwrot podlega warunkom dostawcy, np. odwołaniu lub istotnej zmianie terminu.
- Automatyczna obsługa zwrotów uruchamia się **co 10 minut**, zamiast co minutę. Następny odczyt oczekującego zwrotu zapisujemy na kolejny termin tego harmonogramu. Dotyczy to statusu Biledo i oczekującej płatności zwrotnej TPay. Ręczne sprawdzenie w Helpdesku jest nadal dostępne. Przejściowy błąd odczytu pozostawia zadanie do następnego sprawdzenia; nie powoduje ponowienia dyspozycji finansowej.
- Dopiero po potwierdzeniu zwrotu biletu HP usuwa jego kod z widoku kupującego i zleca częściowy zwrot tej samej ceny detalicznej przez TPay sandbox. Pozostałe bilety zachowują ważność. Po zwrocie wszystkich biletów zamówienie jest anulowane, checkout przechodzi przez `REFUND_PENDING` do `REFUNDED` po zakończeniu wszystkich płatności zwrotnych. Historia kwot zakupu i rejestr biletów pozostają zachowane.
- Wynik TPay `done` albo kartowe `authorized` kończy zwrot. `pending` i inne stany oczekujące są odpytywane. Odmowa, przerwane przetwarzanie lub niejasna odpowiedź trafiają do `REVIEW`. Flaga próby płatniczej jest zatwierdzana przed wysłaniem żądania: nie ponawiamy automatycznie niejednoznacznego zwrotu pieniędzy.
- `POST /.../{hash}/refunds/{id}/check` odczytuje stan. Operator może podać istniejące `paymentReference`, aby powiązać zwrot po utraconej odpowiedzi. Backend sprawdza transakcję TPay, kwotę i walutę oraz potwierdzenie Biledo. Przycisk nie tworzy kolejnego zwrotu TPay.

### Mail po zakończeniu zwrotu

`ExternalRefundMailer` uruchamia kolejkę co 10 minut. Każdy bilet otrzymuje osobną wiadomość **dopiero po zapisaniu `REFUNDED`**, a nie przy samym `refund_confirmed` Biledo. Mail trafia na adres kupującego z zamówienia HP i podaje numer zamówienia, numer zwrotu, nazwę biletu, ilość 1, kwotę detaliczną w PLN oraz informację o unieważnieniu tego biletu. Nie zawiera kodu wejścia, danych dostępowych ani uzasadnienia operatora. Sandbox ma prefiks `[TEST]` i informację o testowych środkach. Obsługa używa istniejącego przekierowania `mail.redirect.all.to`; na TST należy skierować ją do skrzynki testowej.

Próba wysyłki i jej identyfikator są zatwierdzane w osobnej transakcji przed SMTP, a wynik jest zapisywany po wysyłce. Wyłączone SMTP nie oznacza sukcesu i pozostawia mail w kolejce. Błąd SMTP, brak odbiorcy lub brak potwierdzenia po 10 minutach wymagają sprawdzenia. Automatyczna kolejka nie ponawia niejasnej wysyłki. SMTP ma limit 30 sekund osobno na połączenie, odczyt i zapis, bez otwartej transakcji bazodanowej. Zakończony zwrot pieniędzy nie jest cofany z powodu błędu maila.

Lista biletów pokazuje `mailStatus` (`PENDING`, `SENDING`, `SENT`, `REVIEW`) i `mailSentAt`. `SENT` oznacza przyjęcie wysyłki przez SMTP; nie jest potwierdzeniem przeczytania ani doręczenia do skrzynki. Operator może odświeżyć listę, sprawdzić doręczenie i zatwierdzić ręczną wysyłkę przez `POST /.../{hash}/refunds/{id}/mail` z `requestKey` (16–64 znaków: litery, cyfry, `_`, `-`). Endpoint weryfikuje przynależność zwrotu do zamówienia, zakończenie płatności i stan wysyłki. Powtórzenie tego samego klucza ostatniej próby nie wysyła ponownie; skutecznie wysłany mail jest blokowany także przy innym kluczu. Nowa świadoma próba po błędzie zapisuje autora i czas. Ponowienie nigdy nie wywołuje Biledo ani TPay. Przy niejasnym wyniku SMTP ręczna ponowna wysyłka może dostarczyć drugą kopię — SMTP nie zapewnia dokładnie jednego doręczenia.

Migracja `add_external_refund_delivery.sql` dodaje pola kolejki. Historyczne zwroty już zakończone przed pierwszym wykonaniem migracji mają `REVIEW`, aby nie rozsyłać zaległych maili automatycznie. Ponowne wykonanie migracji zachowuje kolejkę oraz zapisane próby i wyniki.

Zlecenie wymaga opłaconego, wydanego zamówienia sandbox. Proces wymaga równocześnie konfiguracji TPay sandbox. Chargeback wstrzymuje automatyczne rozliczenie. Nie ma ścieżki produkcyjnych zwrotów ani samodzielnego zwrotu klienta. Opłacone zamówienie bez wydanego biletu pozostaje w procedurze odzyskania i ręcznego wyjaśnienia. [API zwrotów TPay](https://api.tpay.com/), [opis zwrotów](https://docs-api.tpay.com/en/refunds/).

### Wyjaśnianie opłaconego zamówienia

Helpdesk odczytuje powód weryfikacji, środowisko i kwoty przez `GET /v1/helpdesk/integrations/external/orders/{hash}`. Przycisk odzyskania używa `POST /v1/helpdesk/integrations/external/orders/{hash}/reconcile`. Backend sprawdza zarejestrowaną wpłatę klienta, referencję istniejącego zamówienia i stan płatności u dostawcy. Jeśli dostawca potwierdził zakup za zapisaną kwotę, HP pobiera i rejestruje jego bilety. Odzyskanie wykonuje odczyt istniejącego zakupu. Nową rezerwację i `payoff` obsługuje zwykła kolejka.

Chargeback, niezgodna kwota wpłaty i historyczny stan weryfikacji bez znanej przyczyny wymagają ręcznego wyjaśnienia. Chargeback usuwa kody z projekcji dla klienta i blokuje dokument. Rejestr źródłowy zachowuje historię. Odpowiedź pracownika kolejki jest zapisywana tylko dla aktualnie przydzielonego zadania, dzięki czemu opóźniony wynik wcześniejszej próby nie nadpisuje nowej realizacji.

## Wdrożenie testowe

Plan całej operacji, kontrolowane skrypty SQL i instalator WP przygotowano w `hellopoland-docs/operations/2026-11-26-biledo-plan-wdrozenia-tst.md`. Generator i lokalne testy materiałów są w `scripts/biledo-tst/`; artefakty migracji trafiają do głównego `upload_tmp/2026-11-26-biledo-tst/`. Nie są to buildy aplikacji ani dowód wdrożenia na serwer.

1. W bazie HP wykonać w kolejności `add_ticket_provider_dictionary.sql`, `add_external_ticket_sales.sql`, `add_external_catalog_links.sql`, `add_external_ticket_delivery.sql`, `add_external_checkout_review.sql`, `add_biledo_extended_sales.sql`, `add_external_refund_delivery.sql` i `add_external_offer_catalog_links.sql`. Ostatnia dodaje trwałą tożsamość oferty niezależną od terminów, potrzebną do importu zbiorczego i uzupełniania katalogu. Migracje można ponowić; niejednoznaczne powiązania ofert wymagają wyjaśnienia zamiast automatycznego scalenia.
2. Udostępnić backend HP, a następnie Helpdesk i WordPress. Sprzedaż Biledo jest domyślnie wyłączona. Od wersji 2.0.20.29 w podpiętym pliku properties można ustawić `biledo.environment=sandbox`, `biledo.clientUuid`, `biledo.clientKey` oraz `biledo.enableSandboxCheckout=true`. Dotychczasowe zmienne `BILEDO_*` są używane jako fallback, gdy odpowiedniej właściwości nie ma w pliku; properties mają pierwszeństwo. Testowe zamówienie tworzy transakcję tylko przy adresie `https://openapi.sandbox.tpay.com`. Na TST ustawić odrębne dane konta TPay i przekierowanie poczty do skrzynki testowej. [Środowiska TPay](https://docs-api.tpay.com/pl/first-steps/environments/)
3. W Helpdesku przygotować ofertę pod testowym obiektem. Włączyć wariant, opublikować ofertę i poczekać na potwierdzenie synchronizacji. Przejść zakup gościa i użytkownika od wyboru wariantu do odebrania biletu oraz skanu dokumentu. Sprawdzić także zakup HelloTicket, ponowioną wpłatę, wygaśnięcie rezerwacji, zwrot i ponowną wysyłkę.

Rozszerzony adapter i zwroty sprawdzono lokalnie na kontrolowanych odpowiedziach API. Zamówienia testowe 4016–4018 zakończyły się statusem `ERROR ACCEPTING`. Próba 24.11.2026 zakończyła się tak samo. Zamówienie 4019 ma UUID `905187bb-d101-49c4-a306-a62b79d10607`, status 3 i brak `duedate`. Biledo musi potwierdzić przyczynę odrzucenia albo wskazać działający termin testowy. Limitowane odczyty miejsc i blokady także wcześniej zwracały błędy 500. Rezerwacja, rozliczenie, skan oraz rzeczywisty zwrot Biledo → TPay pozostają do odbioru na TST po naprawie sandboxa. W tym rozszerzeniu nie wykonano nowych zewnętrznych zakupów ani zwrotów.

### Udany test API 25.11.2026

Zamówienie sandbox **4021** (`f9bea29c-474f-448b-8ddf-d6c4a1bcdf47`), jeden bilet bez numeracji i limitu za 45 PLN, osiągnęło `ACCEPTED`. Jedno wywołanie `payoff` zakończyło się przejściem przez `WAITING FOR PAYOFF` do `PAID` i wydaniem biletu `sold`. Potwierdzono zgodność UUID, partnera, terminu 26.11.2026 09:00, wariantu i miejsca, format tekstowego kodu 16 cyfr oraz lokalne wygenerowanie i odczyt QR. Ponowne odczyty zwróciły ten sam bilet i stabilny kod. Kodów wejścia nie zapisano w śladach testu.

Zamówienie po pobraniu nadal miało `200 — PAID`; nie zaobserwowano `300 — PICKED`. Backend dopuszcza oba stany jako opłacone. Zwrócony termin rozliczenia przypadał po godzinie rozpoczęcia terminu, co wymaga potwierdzenia z Biledo. Test dotyczył bezpośredniego sandbox API; nie potwierdza jeszcze ścieżki HP → TPay → Biledo, wysyłki, fizycznego skanu ani zwrotu. Szczegóły i granice testu: `hellopoland-docs/operations/2026-11-25-biledo-sandbox-4021.md`.

25.11.2026 wykonano także pojedyncze zgłoszenie zwrotu biletu 4021. Biledo zwróciło HTTP 200 i zmieniło stan z `sold` na `refund_requested`. Przez około 95 sekund nie potwierdziło `refund_confirmed`; zamówienie pozostało `PAID`. Potwierdzono przyjęcie zgłoszenia, a nie zatwierdzenie zwrotu. Nie ponawiano żądania i nie uruchamiano TPay. Zachowanie odpowiada rozdzieleniu etapów zgłoszenia i zatwierdzenia w `ExternalRefundWorker`.

**26.11.2026, godz. 09:43:** ponowny odczyt biletu 4021 potwierdził **`refund_confirmed`**. Zamówienie miało kod stanu `500` w odpowiedzi HTTP 200; znaczenia tego kodu nie opisuje użyta specyfikacja. Zatwierdzenie zwrotu odczytujemy ze stanu biletu, zgodnie z `ExternalRefundWorker`. W tym sprawdzeniu nie ponawiano zgłoszenia i nie wywoływano TPay. Dla zamówienia 4021 potwierdzono pełny cykl API Biledo od zakupu do zatwierdzonego zwrotu, z granicami opisanymi w dokumentacji operacyjnej.
