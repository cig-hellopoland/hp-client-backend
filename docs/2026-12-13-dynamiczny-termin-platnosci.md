# HP 2.0.20.46 · Dynamiczny termin płatności na TST

Przygotowałem wydanie na gałęzi `codex/biledo-integration` z profilem `-Ptst`. Zamówienia 3209 i 3211 w poprzednim wydaniu zatrzymała reguła wymagająca 30 minut pozostałej rezerwacji. Wcześniejsze zakupy w stanie REVIEW nie zostaną automatycznie wznowione.

## Reguły

- Dla koszyka z Biledo biorę najwcześniejszy z terminów wyznaczonych przez limit HP i czasy wygaśnięcia poszczególnych rezerwacji po odjęciu ich zapasów. Limit HP to `shared.checkout.paymentMinutes` (20 minut na TST).
- Używam terminu `Order.duedate` z Biledo. Dla Biledo w sandboxie przyjąłem 3 minuty zapasu. Opcjonalne `shared.checkout.biledoMarginMinutes` nadpisuje zapas Biledo w środowisku, w którym je ustawiono. Poza sandboxem bez tego wpisu stosuję `shared.checkout.marginMinutes`. Dla HT i pozostałych dostawców zachowuję ten ogólny zapas (10 minut na TST).
- Zachowuję osobny endpoint dla sprzedaży wyłącznie HT i dotychczasowe warunki dla koszyka bez Biledo. W koszyku mieszanym nadal wymagam poprawnej konfiguracji czasu HT.
- Przygotowując zakup, a następnie tuż przed otwarciem płatności, wymagam minimum 3 minut pozostałego czasu po odjęciu zapasów. W drugim kroku odczytuję od dostawców aktualne rezerwacje. Sprawdzam także status i kwotę. Termin mogę już tylko skrócić. W razie braku czasu zapisuję REVIEW z powodem RESERVATION_WINDOW_TOO_SHORT i nie wywołuję Tpay.

| Pozostało w chwili kontroli | Czas do terminu HP |
|---|---|
| Biledo sandbox 10 minut | 7 minut |
| Biledo sandbox 9 minut, HT 40 minut | 6 minut |
| Biledo sandbox 10 minut, HT 15 minut | 5 minut |
| Biledo sandbox 35 minut | 20 minut |
| Biledo sandbox 5 minut 59 sekund | Brak otwarcia płatności |

Przykłady są obliczeniowe. Czas przygotowania i przekierowania zużywa część okna. Samodzielny odczyt `expiresAt` z zamówienia 3211 nie określa długości pierwotnej rezerwacji.

Termin zapisuję w istniejącym `shared_purchase.payment_deadline`. HP zwraca go w `paymentDeadline`, przestaje pokazywać link po terminie i kontroluje czas odbioru podpisanego powiadomienia. Spóźniona wpłata trafia do weryfikacji bez automatycznego wydania biletów. Nie zmieniałem parametrów transakcji po stronie Tpay. Link otwarty wcześniej u operatora może pozostać aktywny poza terminem HP.

## Weryfikacja i wdrożenie

W dwóch uruchomieniach sprawdziłem 302 różne testy. Pierwszy przebieg pominął 13 testów PostgreSQL. Ponowiłem wszystkie objęte tym klasy na pustej, lokalnej instancji PostgreSQL 18 i zatrzymałem ją po testach. Sprawdziłem zasymulowane skrócenie blokady w drugim odczycie, brak wywołania Tpay przy za małej rezerwie, jedną płatność dla koszyka mieszanego i granicę akceptacji powiadomienia. Nie wykonywałem rzeczywistej płatności.

1. 13 grudnia 2026 o 21.05 operator przełączył backend HP na TST na obraz `hpl-backend:rel-20261213_205554` (2.0.20.46). Na GREEN potwierdził sumę SHA-256 WAR `1a9653f8ba61eddcd19532c50bd603148fabd166a41209a3b7c3d8745502cf8e`. Po przełączeniu na 8180 potwierdził zgodność obrazu, status OK w WildFly i 14 kategorii w API. Poprzedni kontener zachował jako `hello_poland_tst__old_20261213_210513`. Nie było wymaganej migracji ani zmian konfiguracji.
2. Operator wdrożył WordPress C3.4 z archiwum czterech zmian i skryptem `deploy-portal-c34-tst.py`. HT i Helpdesk pozostały bez zmian.
3. Na publicznym TST 13 grudnia o 21.15.37 rozpocząłem nową próbę dla jednego biletu Biledo. Helpdesk potwierdził dla zamówienia HP 3213 stan AWAITING_PAYMENT i termin płatności HP do 21.23.00. Zakup przeszedł do etapu OPEN_PAYMENT, po czym otrzymał FAILED_OPEN_PAYMENT. Nie było przekierowania ani wpłaty.

## Diagnoza po wdrożeniu

13 grudnia o 20:16:50 i 20:17:10 UTC w logach HP wystąpił HTTP 403 z `/oauth/auth` Tpay, za każdym razem w tej samej sekundzie co błąd OPEN_PAYMENT. Identyfikatory wspólnych zakupów są różne. W `TPayClient` odmowa OAuth przerywa operację przed wysłaniem żądania utworzenia transakcji. Pięć odmów dostępu EJB dotyczyło odczytów profilu i listy partnerów Helpdesku. Nie stwierdziłem odmowy uprawnień EJB dla metod zakupowych w tych logach.

Wynik potwierdza dojście do autoryzacji Tpay. Do sprawdzenia po przywróceniu dostępu pozostają utworzenie transakcji, przekierowanie, wpłata i wydanie biletu. Czas oczekiwania na wynik obejmuje cykle dwóch harmonogramów HP oraz odczyty statusu WP. Logi nie podają czasu trwania pojedynczego żądania OAuth.
