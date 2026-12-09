# Raporty sprzedaży — backend 2.0.20.41, 2026-12-09

Przygotowano na `codex/biledo-integration`, bez wdrożenia i prawdziwych zakupów. Raporty obsługują zarówno zapis z `shared_purchase` / `shared_purchase_part`, jak i dotychczasowe zamówienia bez zakupu nadrzędnego. Ta zmiana raportów nie przełącza ścieżki zakupowej koszyków wyłącznie HP.

## Poziomy danych

- Pozycja biletu: `orderEntryId`, liczba, cena, `entryValue`, zwroty i metadane dostawcy. Wartości pozycji są addytywne w widocznym zakresie raportu.
- Zamówienie dostawcy: `bookingId` i `orderValue`. Dla wspólnego zakupu wartość pochodzi z zamrożonego `shared_purchase_part.total_minor`. Ograniczony zakres partnera/obiektu pokazuje tylko wartość jego dostępnych pozycji.
- Zakup klienta: `purchaseKey`. Wszystkie części zakupu nadrzędnego otrzymują ten sam klucz; dawne zamówienie otrzymuje `order:<id>`. Zakup liczymy przez unikalne klucze, a zamówienia dostawców osobno przez `bookingId`.
- Cała wpłata: `purchasePaidMinor` jest wartością zarejestrowaną w `shared_purchase.paid_minor`, a nie sumą kopii tej wartości na zamówieniach dostawców. Dla dawnego pojedynczego zakupu zewnętrznego korzystamy z własnego zapisu wpłaty checkoutu.

`purchaseTotalMinor` oznacza wartość całego zakupu; `purchasePaidAt` datę rejestracji wpłaty. `purchaseState` opisuje zakup, `paymentState` wpłatę, a istniejące `status` / `providerState` realizację zamówienia dostawcy. Wpłata może być prawidłowa, mimo że część biletów wymaga wyjaśnienia.

Potwierdzenie starego zamówienia HT nie dowodzi konkretnej kwoty wpływu: istnieje również potwierdzanie operatorskie. Takie wiersze mają `LEGACY_UNKNOWN` i pustą kwotę wpłaty. Potwierdzone zamówienie zerowe ma `FREE` i kwotę zero. Nowy zakup z brakiem powiązania/snapshotu otrzymuje `MISSING` / `UNKNOWN`, bez domyślnego uznawania go za stare zamówienie.

## Filtry, daty i zakres

Okres sprzedaży nowych zakupów jest określany przez `shared_purchase.created_at`, więc zapis dzieci tuż po północy nie rozdziela jednego zakupu między dwa okresy. Stare zamówienia używają `orders.date`. Raport dnia wydarzenia nadal filtruje datę biletu. Wyznaczenie końca zakresu nie zmienia przekazanego obiektu daty.

Kwota całego zakupu i cała wpłata są dostępne wyłącznie rolom `root`, `admin`, `helpdesk_support` bez ograniczeń partnera/obiektu i bez wybranego filtra partnera. Pozostałe raporty mają `paymentScope=SCOPED`, puste kwoty nadrzędne i pusty `purchaseHash`. Do grupowania dostają skrót UUID, który nie jest odnośnikiem do publicznego statusu całego koszyka. Przy ograniczonym zakresie również `orderValue` nie ujawnia biletów innych partnerów znajdujących się w tym samym zamówieniu HT.

Filtr dostawcy, środowiska lub rodzaju biletu może pozostawić tylko część zakupu. Wtedy wartość pozycji dotyczy filtra, natomiast uprawniony widok pełnej wpłaty nadal pokazuje kwotę całego powiązanego zakupu. Helpdesk opisuje tę różnicę w podsumowaniu. Brak danych nie jest przedstawiany jako potwierdzona wpłata zero.

Wpłaty są kwotami zarejestrowanymi przed odjęciem zwrotów, nie saldem bankowym. Zwroty widocznych pozycji i kwoty B2B pozostają osobnymi danymi. Raport obejmuje również inne stany zamówień zgodnie z filtrami; suma wartości wszystkich widocznych pozycji nie oznacza automatycznie opłaconej sprzedaży.

## Eksport i zgodność

- API Helpdesku nadal zwraca szczegółowe wiersze biletów. Pola zakupu mogą powtarzać się w JSON; odbiorca grupuje je przez `purchaseKey` i nie sumuje powtórzonych kwot nadrzędnych.
- Eksport serwerowy `/helpdesk/analytics/orders` dopisuje dziewięć kolumn zakupu/wpłaty po dotychczasowych 20 kolumnach. Kwota całego zakupu i wpłaty występuje tylko w pierwszym widocznym wierszu danego klucza.
- CSV partnera zachowuje pierwsze 12 kolumn i dopisuje dziewięć bezpiecznych kolumn zakupu. Nie przywraca usuniętych pól Helpdesku i nie ujawnia wpłaty ani UUID wspólnego koszyka.
- API `/partner/analytics/sales` zachowuje wiersze zamówień i ich dotychczasowe pola/akcje, dodając obiekt `purchase` z bezpiecznym kluczem. Nie podstawiamy jednego dziecka w miejsce całego zakupu ani nie zmieniamy odnośników wysyłki biletów.
- Eksport CSV tworzony przez Helpdesk stosuje te same filtry co podgląd. Kwoty zakupu i wpłaty podaje raz na zakup, `orderValue` raz na zamówienie dostawcy; pierwszy wiersz wyznacza dopiero po filtrach. Kwoty pozycji i zwrotów pozostają addytywne. Zachowano wybór kolumn zapisany przez operatora.

Odczyt metadanych zakupu jest grupowany w paczki do 500 identyfikatorów zamówień uprzednio ograniczonych uprawnieniami raportu. Nowe kolumny nie wymagają nowych uprawnień użytkowników.

## Wdrożenie i weryfikacja

Kolejność: **backend 2.0.20.41 → Helpdesk 1.6.19**. Nie przygotowano nowych migracji ani paczki WP. Wymagana jest wcześniejsza migracja Biledo `add_shared_purchase.sql` z wydania 2.0.20.40 oraz poprzednie tabele biletów zewnętrznych. Aktualny plan wdrożenia wspólnego checkoutu pozostaje osobną instrukcją.

Źródła Biledo: `tmp/mixed-checkout/backend` i `tmp/mixed-checkout/helpdesk`. W worktree backendu Maven korzysta z `-Dmaven.gitcommitid.nativegit=true`; WAR i pakiet Helpdesku buduje użytkownik.

Weryfikacja lokalna obejmuje testy grupowania koszyka mieszanego, zwykłych i darmowych zakupów, historycznych braków wpłaty, filtrów, niepełnej realizacji, eksportów i zakresów partnerów. Rzeczywisty lokalny PostgreSQL sprawdza zapytanie Hibernate i metadane przy przejściu przez północ. Testy Helpdesku sprawdzają jednokrotne kwoty w CSV również po odfiltrowaniu pierwszego wiersza, liczniki, filtry kwot/statusów i istniejące preferencje kolumn. Nie pobierano danych serwera ani nie wykonywano płatności, payoff lub zwrotów.

Wynik końcowy: **40 testów backendu i 45 testów Helpdesku bez błędów; bez pominiętych testów backendu**. Sprawdzono również kompilację i ESLint zmienionych plików raportu (z uwzględnieniem końców linii Windows). Są to wyniki lokalne; nie potwierdzają wdrożenia ani odbioru TST.
