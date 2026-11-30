# Raport sprzedaży dostawców — przygotowanie lokalne

Wersja backendu: 2.0.20.37. Wymagany Helpdesk: 1.6.17.
Zmiana przygotowana na `codex/biledo-integration`; nie oznacza wdrożenia ani odbioru na TST.

## Zakres

Rozszerzony został istniejący raport „Ostatnia sprzedaż”. Jeden wiersz nadal odpowiada pozycji zamówienia HP, nie pojedynczemu kodowi biletu. Dane pochodzą z zakupów zapisanych w HP; zamówienia wykonane bezpośrednio w API sandboxu Biledo nie pojawią się tutaj automatycznie.

`GET /helpdesk/analytics/sales` zachowuje parametry `fromDate`, `toDate`, `partnerId` i przyjmuje opcjonalnie:

- `providerCode` — kod ze słownika `ticket_provider`; nieznany kod jest odrzucany;
- `environment` — zapisane środowisko, np. `sandbox`, `production`; `unknown` wybiera brak zapisu;
- `issuedOnly=true` — dla dostawców zewnętrznych zakupy z co najmniej jednym zapisanym wydanym biletem, także później zwróconym. Dla starej ścieżki HelloTicket zachowana jest interpretacja potwierdzonego zamówienia.

Domyślnie raport zachowuje dotychczasowy zakres statusów. Zakupy bez wydanych biletów można nadal przeglądać diagnostycznie.

`GET /helpdesk/analytics/ticket-providers` udostępnia kod i nazwę słownika tym samym rolom co raport: root, admin, salesman, helpdesk_partner_manager, helpdesk_content_manager, helpdesk_support. Nie wymaga dostępu administratora do zakładki integracji. Odpowiedzi mają `Cache-Control: no-store`.

## Pochodzenie i uprawnienia

Dostawca jest ustalany z `order.ticketProviderCode`, a przy braku oznaczenia z utrwalonego checkoutu zewnętrznego. Starszy zakup bez obu oznaczeń jest traktowany jako HelloTicket, zgodnie ze starą ścieżką zakupu. Zmiana dostawcy aktualnej oferty nie zmienia historii sprzedaży. Nazwa prezentacyjna pochodzi z aktualnego słownika; nieznany historyczny kod pozostaje widoczny jako kod.

Metadane checkoutu są pobierane dopiero dla pozycji dopuszczonych przez istniejący zakres partnerów/obiektów użytkownika. Odczyt jest grupowany po 500 identyfikatorów. Wyszukiwanie biletów i zwrotów uwzględnia jednocześnie zamówienie, kod dostawcy i środowisko. Brak checkoutu zewnętrznego lub sprzeczny kod dostawcy daje jawny stan do sprawdzenia, bez wymyślonych liczb wydanych biletów.

## Kwoty i zwroty

- `ticketQuantity`, `ticketPrice` i `orderValue` zachowują znaczenie starego raportu. Wartość całego zamówienia powtarza się przy jego pozycjach — nie należy sumować tej kolumny jako wartości pozycji.
- `entryValue` to wartość konkretnej pozycji HP w groszach, przed odjęciem późniejszych zwrotów.
- `providerOrderValue` to oryginalna kwota B2B z checkoutu (`provider_total`), w PLN jako tekst dziesiętny. To zapis wyceny zakupu, nie rozliczenie netto po zwrotach ani faktura dostawcy. Jest osobna od ceny detalicznej HP.
- `issuedTicketQuantity` liczy wszystkie utrwalone wydane bilety, także później anulowane.
- `providerCancelledTicketQuantity` liczy bilety o stanie `refund_confirmed` u dostawcy.
- `refundedTicketQuantity` i `refundedValue` obejmują wyłącznie zakończone zwroty płatności `REFUNDED`; samo zatwierdzenie anulowania przez Biledo nie oznacza zwrotu pieniędzy klientowi.

Brak danych dostawcy pozostaje pusty; nie oznacza zera. Dla legacy HT nie deklarujemy liczby wydanych kodów na podstawie tej zewnętrznej ewidencji. Raport nie zwraca kodów dostępu ani obrazów QR. Starsze endpointy eksportów `/analytics/orders` Helpdesku i Partnera zachowują formaty 20/12 kolumn.

## Weryfikacja i wdrożenie

Lokalnie sprawdzono zakres partnera, historię dostawcy, przyszłego dostawcę, nieopłacony zakup, częściowy i pełny zwrot, niespójne dane oraz dotychczasowe eksporty. Test SQL na lokalnym PostgreSQL sprawdza brak mieszania środowisk i mnożenia kwot przy łączeniu biletów ze zwrotami.

Wdrożenie: najpierw backend 2.0.20.37, następnie Helpdesk 1.6.17. Bez nowej migracji i zmian WP; wymagane są dotychczasowe migracje integracji Biledo. Po wdrożeniu należy sprawdzić w raporcie Biledo → Sandbox → „Tylko zakupy z wydanymi biletami” i pobrać CSV. Odbiór na TST pozostaje do wykonania po wdrożeniu przez operatora.
