# Oferty i zamówienia dostawców zewnętrznych

Wybór ścieżki opiera się na kodzie z `ticket_provider`. `HELLOTICKET` zachowuje swój bieżący checkout. Pozostałe kody działają przez `ExternalTicketAdapter`. Adapter zgłasza swój kod jako bean CDI. Słownik, checkout i rejestr biletów obsługują dowolny taki kod. Brak adaptera blokuje zakup. Partner i obiekt pozostają rekordami HP, pod którymi mogą działać oferty z różnych systemów.

## Synchronizacja

Zadanie HT pobiera wyłącznie oferty oznaczone `HELLOTICKET` i sprawdza ten sam kod w zapisie dostępności. Odczyt kalendarza i pul HT także pomija pozostałe oferty.

Zadanie dostawców zewnętrznych sprawdza aktywne warianty w `external_ticket_option` u adaptera odpowiadającego ofercie. Aktualizuje dostępność tylko dla tej oferty i tego kodu. Brak aktualnego wariantu, konfiguracji lub odpowiedzi wymaganej do sprzedaży powoduje niedostępność. Wynik odczytu starszy niż 10 minut wymaga odświeżenia przed pokazaniem wariantu i rozpoczęciem zakupu. Harmonogram odczytu działa co 5 minut. Termin, miejsce i wariant pozostają referencjami dostawcy, a cena detaliczna jest wartością HP w groszach.

## Checkout i bilety

### Zapis oferty roboczej w Helpdesku

Administrator używa `POST /v1/helpdesk/integrations/biledo/drafts` z identyfikatorem obiektu HP, UUID partnera, wydarzenia, terminu i wariantu Biledo oraz nazwą oferty i ceną detaliczną w groszach. Backend odczytuje termin i cennik z Biledo. Zapisuje wyłącznie wariant z jednym pasującym miejscem nienumerowanym bez limitu. Oferta powstaje w HP pod istniejącym obiektem i jego partnerem. Ma status nieopublikowanej, a wariant zaczyna z wyłączoną sprzedażą.

Ponowny zapis identycznego wariantu zwraca wcześniej nadaną referencję. Kolejny termin tego samego wydarzenia i miejsca można dodać do tej samej nieopublikowanej oferty. Istniejąca oferta wybrana do powiązania musi mieć tego samego dostawcę i obiekt. W zakładce integracji można utworzyć lub przypiąć partnera i obiekt, wczytać zapisane warianty, edytować ceny, włączać warianty oraz sprawdzać wynik synchronizacji. Publikacja oferty wymaga opublikowanego obiektu i co najmniej jednego włączonego, przyszłego wariantu. Katalog publiczny pokazuje warianty po potwierdzeniu dostępności przez synchronizację.

### API sprzedażowe

Ścieżki pilotażu są względne wobec `/v1/market`:

- `GET /sight-events/{id}/external-ticket-options` zwraca `ticketRef`, `provider`, `entryAt`, `name` i `priceMinor`.
- `POST /orders/external` przyjmuje jeden wariant z polami `ticketRef`, `requestKey` (UUID do ponowienia żądania), `quantity`, `priceMinor`, `acceptsTerms` i `details` z danymi kupującego. Odpowiedź HTTP 202 zawiera `orderHash` i `checkoutStatus`.
- `GET /orders/external/{hash}` zwraca stan realizacji i udostępnia `redirectUrl`, gdy rezerwacja pozwala rozpocząć płatność.
- TPay przesyła podpisane powiadomienie na istniejący adres `POST /orders/{hash}/ackPayment`. Backend weryfikuje transakcję, kwotę oczekiwaną i wpłaconą oraz PLN, jeśli powiadomienie podaje walutę. [Dokumentacja powiadomień TPay](https://docs-api.tpay.com/pl/webhooks/)

Zapisujemy dostawcę i referencje na zamówieniu przed rezerwacją. Kolejka zapisuje etapy wyceny, rezerwacji, płatności, rozliczenia u dostawcy i pobrania biletów. Przy niejednoznacznym wyniku zlecenia, wygaśnięciu rezerwacji po wpłacie lub innej wpłaconej kwocie zamówienie trafia do `REVIEW`. System nie ponawia automatycznie zakupu, który mógł się już wykonać. Ponowienie powiadomienia o tej samej wpłacie korzysta z istniejącego stanu.

Gotowy bilet jest zapisany pod kluczem dostawca, środowisko i identyfikator biletu. Kod wejścia przechowujemy jako tekst. Po zapisaniu kompletu rejestr wystawia tę samą wartość w istniejącym widoku „Moje bilety”. Status HP zmienia się na potwierdzony po zapisie biletów. Kupujący dostaje e-mailem prywatny adres dokumentu do wydruku z kodem QR. Działa on dla zakupu gościa. Helpdesk pokazuje stan realizacji i wysyłki, a kopię wysyła na adres podany w zamówieniu. Adres biletu pozostaje identyczny przy ponownej wysyłce. Po zweryfikowanym powiadomieniu TPay o chargebacku zamówienie trafia do weryfikacji, a adres dokumentu przestaje otwierać bilet.

### Wyjaśnianie opłaconego zamówienia

Helpdesk odczytuje powód weryfikacji, środowisko i kwoty przez `GET /v1/helpdesk/integrations/external/orders/{hash}`. Przycisk odzyskania używa `POST /v1/helpdesk/integrations/external/orders/{hash}/reconcile`. Backend sprawdza zarejestrowaną wpłatę klienta, referencję istniejącego zamówienia i stan płatności u dostawcy. Jeśli dostawca potwierdził zakup za zapisaną kwotę, HP pobiera i rejestruje jego bilety. Odzyskanie wykonuje odczyt istniejącego zakupu. Nową rezerwację i `payoff` obsługuje zwykła kolejka.

Chargeback, niezgodna kwota wpłaty i historyczny stan weryfikacji bez znanej przyczyny wymagają ręcznego wyjaśnienia. Chargeback usuwa kody z projekcji dla klienta i blokuje dokument. Rejestr źródłowy zachowuje historię. Odpowiedź pracownika kolejki jest zapisywana tylko dla aktualnie przydzielonego zadania, dzięki czemu opóźniony wynik wcześniejszej próby nie nadpisuje nowej realizacji.

## Wdrożenie testowe

1. W bazie HP wykonać w kolejności `add_ticket_provider_dictionary.sql`, `add_external_ticket_sales.sql`, `add_external_catalog_links.sql`, `add_external_ticket_delivery.sql` i `add_external_checkout_review.sql`. Migracje można ponowić.
2. Udostępnić backend HP, a następnie Helpdesk i WordPress. Sprzedaż Biledo jest domyślnie wyłączona. Adapter pilotażu używa `BILEDO_ENVIRONMENT=sandbox` i `BILEDO_ENABLE_SANDBOX_CHECKOUT=true`. Testowe zamówienie tworzy transakcję tylko przy adresie `https://openapi.sandbox.tpay.com`. Na TST ustawić odrębne dane konta TPay i przekierowanie poczty do skrzynki testowej. [Środowiska TPay](https://docs-api.tpay.com/pl/first-steps/environments/)
3. W Helpdesku przygotować ofertę pod testowym obiektem. Włączyć wariant, opublikować ofertę i poczekać na potwierdzenie synchronizacji. Przejść zakup gościa i użytkownika od wyboru wariantu do odebrania biletu oraz skanu dokumentu. Sprawdzić także zakup HelloTicket, ponowioną wpłatę, wygaśnięcie rezerwacji, zwrot i ponowną wysyłkę.

Adapter Biledo obsługuje w pilotażu jeden wariant terminu nienumerowanego bez limitu miejsc i bez dodatkowego regulaminu dostawcy. Zamówienia testowe 4016–4018 zakończyły się statusem `ERROR ACCEPTING`. Próba 24.11.2026 zakończyła się tak samo. Zamówienie 4019 ma UUID `905187bb-d101-49c4-a306-a62b79d10607`, status 3 i brak `duedate`. Biledo musi potwierdzić przyczynę odrzucenia albo wskazać działający termin testowy. Rezerwacja, rozliczenie i skan rzeczywistego biletu Biledo pozostają do potwierdzenia. Obsługę zwrotu opłaconego biletu w Biledo i zwrotu pieniędzy w TPay trzeba odebrać na TST.
