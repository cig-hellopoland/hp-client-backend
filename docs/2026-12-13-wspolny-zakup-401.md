# Wspólny zakup gościa na TST · 2.0.20.45

13 grudnia 2026 o 19.56.17 czasu polskiego nginx obsłużył `OPTIONS /v1/market/purchases` z kodem 200 i `POST` z kodem 401. Nie było kolejnego odczytu statusu w badanym oknie. O 19.56.00 w logu WildFly wystąpiły `EJBAccessException`, `WFLYEJB0364` i odwołanie do `PurchaseWorker.run` w linii 24. To wywołanie `transactions.due()` w harmonogramie, wcześniejsze od POST. Log nie zawiera stosu konkretnego POST. Nie potwierdza rezerwacji ani wywołania Tpay.

## Przyczyna w kodzie

Na lokalnym EJB `PurchaseTransactions` tylko `refreshFulfilment` miało przypisane role. Przy włączonym [default-missing-method-permissions-deny-access w WildFly 34](https://docs.wildfly.org/34/wildscribe/subsystem/ejb3/index.html) pozostałe metody takiego komponentu bez własnych uprawnień podlegają odmowie. Uprawnienie na wejściowym `PurchaseService` nie przechodzi na drugi komponent. `EJBAccessExceptionHandler` dla gościa zwraca pustą odpowiedź 401. To odpowiada komunikatowi o błędzie odczytu w WP.

## Zakres poprawki

- Dodałem jawne `@PermitAll` tylko na lokalnych metodach `start`, `existing`, `status` i `notification`. Pozostawiłem weryfikację podpisu w `PurchaseService.ack` i sprawdzenie kwoty oraz terminu. Nie wystawiłem nowych metod REST.
- Nadałem harmonogramowi `PurchaseWorker` rolę techniczną `purchase_worker` przez `@RunAs`. Ograniczyłem osiem metod przetwarzania do tej roli. Nie przypisujemy jej użytkownikom. Ręczne odświeżanie nadal wymaga roli root, admin lub helpdesk_support na obu warstwach.
- Do wdrożenia jest wyłącznie backend HP z profilem `-Ptst`. Bez migracji, zmian kont, konfiguracji WildFly i ustawień płatności.

## Weryfikacja

Przed zmianą dwie z trzech kontroli adnotacji w `PurchaseAccessTest` nie przeszły. Po zmianie przeszło 50 testów z 10 klas, bez pominięć. W porównaniu z WAR 2.0.20.44 z TST zmieniły się klasy PurchaseTransactions wraz z rekordami, PurchaseWorker oraz metadane Maven i Git. Testy lokalne nie uruchamiały WildFly.

## Wynik wdrożenia na TST

Na GREEN kontrola pustego zakupu gościa zwróciła 409 z komunikatem walidacyjnym. Nieistniejący zakup zwrócił 404, a ten sam odczyt bez logowania w Helpdesku zwrócił 401. W zbadanym oknie 45 sekund nie wystąpiły błędy EJBAccessException ani WFLYEJB0364. O 20.30 czasu polskiego operator przełączył TST na obraz `hpl-backend:rel-20261213_200908`. WildFly potwierdził aktywny WAR ze statusem OK.

O 20.34 powtórzyłem na WP C3.3 próbę zakupu jednego biletu Biledo za 14 zł. W Helpdesku potwierdziłem rezerwację w sandboxie dla zamówienia HP 3209. Stan dostawcy w HP to `AWAITING_PAYMENT`. Harmonogram obsłużył zakup, ale w `PurchaseTransactions.advance` kontrola czasu zakończyła się stanem `REVIEW` z powodem `RESERVATION_WINDOW_TOO_SHORT`. Przy ustawieniach 20 + 10 minut `PurchasePolicy.deadline` wymaga co najmniej 30 minut pozostałych w chwili kontroli. HP nie przeszedł do otwarcia płatności Tpay. Nie zmieniałem konfiguracji ani nie ponawiałem tego zamówienia.
