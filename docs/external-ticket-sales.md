# Oferty i zamówienia dostawców zewnętrznych

Wybór ścieżki opiera się na kodzie z `ticket_provider`. `HELLOTICKET` zachowuje swój bieżący checkout. Pozostałe kody działają przez `ExternalTicketAdapter`. Adapter zgłasza swój kod jako bean CDI. Słownik, checkout i rejestr biletów obsługują dowolny taki kod. Brak adaptera blokuje zakup. Partner i obiekt pozostają rekordami HP, pod którymi mogą działać oferty z różnych systemów.

## Synchronizacja

Zadanie HT pobiera wyłącznie oferty oznaczone `HELLOTICKET` i sprawdza ten sam kod w zapisie dostępności. Odczyt kalendarza i pul HT także pomija pozostałe oferty.

Zadanie dostawców zewnętrznych sprawdza aktywne warianty w `external_ticket_option` u adaptera odpowiadającego ofercie. Aktualizuje dostępność tylko dla tej oferty i tego kodu. Brak aktualnego wariantu, konfiguracji lub odpowiedzi wymaganej do sprzedaży powoduje niedostępność. Termin, miejsce i wariant pozostają referencjami dostawcy, a cena detaliczna jest wartością HP w groszach.

## Checkout i bilety

### Zapis oferty roboczej w Helpdesku

Administrator używa `POST /v1/helpdesk/integrations/biledo/drafts` z identyfikatorem obiektu HP, UUID partnera, wydarzenia, terminu i wariantu Biledo oraz nazwą oferty i ceną detaliczną w groszach. Backend odczytuje termin i cennik z Biledo. Zapisuje wyłącznie wariant z jednym pasującym miejscem nienumerowanym bez limitu. Oferta powstaje w HP pod istniejącym obiektem i jego partnerem. Ma status nieopublikowanej, a wariant zaczyna z wyłączoną sprzedażą.

Ponowny zapis identycznego wariantu zwraca wcześniej nadaną referencję. Kolejny termin tego samego wydarzenia i miejsca można dodać do tej samej nieopublikowanej oferty. Zmiana ceny wcześniej zapisanego wariantu wymaga osobnej operacji edycji.

### API sprzedażowe

Ścieżki pilotażu są względne wobec `/v1/market`:

- `GET /sight-events/{id}/external-ticket-options` zwraca `ticketRef`, `provider`, `entryAt`, `name` i `priceMinor`.
- `POST /orders/external` przyjmuje jeden wariant z polami `ticketRef`, `requestKey` (UUID do ponowienia żądania), `quantity`, `priceMinor`, `acceptsTerms` i `details` z danymi kupującego. Odpowiedź HTTP 202 zawiera `orderHash` i `checkoutStatus`.
- `GET /orders/external/{hash}` zwraca stan realizacji i udostępnia `redirectUrl`, gdy rezerwacja pozwala rozpocząć płatność.
- TPay przesyła podpisane powiadomienie na istniejący adres `POST /orders/{hash}/ackPayment`. Backend weryfikuje transakcję, kwotę oczekiwaną i wpłaconą oraz PLN, jeśli powiadomienie podaje walutę. [Dokumentacja powiadomień TPay](https://docs-api.tpay.com/pl/webhooks/)

Zapisujemy dostawcę i referencje na zamówieniu przed rezerwacją. Kolejka zapisuje etapy wyceny, rezerwacji, płatności, rozliczenia u dostawcy i pobrania biletów. Przy niejednoznacznym wyniku zlecenia, wygaśnięciu rezerwacji po wpłacie lub innej wpłaconej kwocie zamówienie trafia do `REVIEW`. System nie ponawia automatycznie zakupu, który mógł się już wykonać. Ponowienie powiadomienia o tej samej wpłacie korzysta z istniejącego stanu.

Gotowy bilet jest zapisany pod kluczem dostawca, środowisko i identyfikator biletu. Kod wejścia przechowujemy jako tekst. Po zapisaniu kompletu rejestr wystawia tę samą wartość w istniejącym widoku „Moje bilety”. Status HP zmienia się na potwierdzony po zapisie biletów. Wysyłka kopii przez HT jest zablokowana dla tych zamówień. Dokument i wysyłka z HP pozostają częścią kolejnego etapu.

## Wdrożenie testowe

1. W bazie HP wykonać `add_ticket_provider_dictionary.sql`, jeśli nie było wcześniej, następnie `add_external_ticket_sales.sql`.
2. Udostępnić nowy backend HP. Sprzedaż Biledo jest domyślnie wyłączona. Adapter pozwala ją uruchomić tylko z `BILEDO_ENVIRONMENT=sandbox` i `BILEDO_ENABLE_SANDBOX_CHECKOUT=true`. Przed włączeniem użyć testowego konta TPay i skonfigurowanej testowej oferty. Wyłączenie flagi zamyka nowe zakupy. Zadania już zapisanych zamówień nadal mogą działać z właściwą konfiguracją dostawcy.
3. W Helpdesku sprawdzić tworzenie oferty roboczej i dokończyć zarządzanie powiązaniami oraz uruchamianiem sprzedaży. Podpiąć checkout i stan realizacji w WordPressie. Przejść zakup od wyboru wariantu do odczytu biletu na czytniku.

Adapter Biledo obsługuje w pilotażu jeden wariant terminu nienumerowanego bez limitu miejsc i bez dodatkowego regulaminu dostawcy. Trzeba potwierdzić w sandboxie działanie rezerwacji, termin jej ważności i format biletu zwracanego po rozliczeniu. Dotychczasowe zamówienie testowe 4016 zakończyło się statusem `ERROR ACCEPTING`.
