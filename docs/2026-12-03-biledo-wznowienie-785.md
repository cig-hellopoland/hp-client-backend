# Wznowienie zamówienia 785 na TST

Operator potwierdził wdrożenie backendu z poprawką dokładności czasu blokad. Ponowny odczyt przez Helpdesk nadal wskazał `REVIEW / WORK_INTERRUPTED`, brak numeru Biledo oraz oczekiwanie na wpłatę. Wcześniejszy odczyt SQL operatora potwierdził brak kwoty B2B i `paid_at`.

Poniższy SQL przygotowano **wyłącznie dla TST, zamówienia 785 i biletu na 4 grudnia 2026 o 09:00**. Operator wykonał go i przekazał wynik `785 | QUOTE`. Przywraca istniejące zamówienie do etapu wyceny; normalny worker może następnie utworzyć rezerwację w sandboxie Biledo i transakcję płatniczą. SQL nie pobiera pieniędzy ani nie wykonuje `payoff`.

Blokuje wiersze zamówienia i procesu w tej samej kolejności co backend. Zmienia oba rekordy atomowo. Status HP wraca do `NEW`, ponieważ `openPaymentForExternalOrder` wymaga tego statusu. Ponowne wykonanie po wznowieniu lub niespełnienie dowolnego warunku daje zero zmienionych rekordów.

```sql
BEGIN;
SET LOCAL lock_timeout = '5s';
WITH target AS MATERIALIZED (
  SELECT c.order_id
  FROM public.orders o
  JOIN public.external_ticket_checkout c ON c.order_id = o.id
  WHERE o.id = 785
    AND o.hash = 'feda538d-bd96-4eca-b49a-d82de2d638bc'
    AND o.ticket_provider_code = 'BILEDO' AND o.status = 'PROBLEM'
    AND o.tpaypaymentid IS NULL AND o.tpaypaymenturl IS NULL
    AND c.provider_code = 'BILEDO' AND c.environment = 'sandbox'
    AND c.state = 'REVIEW' AND c.review_reason = 'WORK_INTERRUPTED'
    AND c.processing = false
    AND c.provider_total IS NULL AND c.provider_order_ref IS NULL
    AND c.reservation_expires_at IS NULL
    AND c.paid_at IS NULL AND c.paid_minor IS NULL
    AND c.quantity = 1 AND c.retail_total_minor = 1100
    AND c.term_ref = '2032c06d-ae74-4ba0-ad49-10ce1cef0c23'
    AND c.entry_at > now()
  FOR UPDATE OF o, c
), reset_order AS (
  UPDATE public.orders o SET status = 'NEW'
  FROM target t WHERE o.id = t.order_id
  RETURNING o.id
)
UPDATE public.external_ticket_checkout c
SET state = 'QUOTE', review_reason = NULL, processing = false,
    updated_at = now(), next_check_at = now()
FROM reset_order o WHERE c.order_id = o.id
RETURNING c.order_id, c.state;
COMMIT;
```

SQL sprawdzono na pustym lokalnym PostgreSQL: wznowienie pojedynczego rekordu i przywrócenie `NEW`, brak zmian w innym zamówieniu, ponowienie bez zmian oraz odmowę przy zapisanej kwocie B2B, referencji dostawcy, wpłacie, transakcji TPay, aktywnym przetwarzaniu i innym środowisku. To sprawdzenie SQL nie potwierdza jeszcze przebiegu zakupu na TST.

## Wynik wznowienia na TST

Ponowny odczyt przez Helpdesk potwierdził `WAITING_RESERVATION` i zapis referencji Biledo `a005ad06-73b6-4dc3-8157-fbaec2d272d0`. Następny odczyt wskazał `REVIEW / PROVIDER_ERROR_OPEN_PAYMENT`, z oczekiwaniem na wpłatę i bez wydanych biletów. Tym samym HP zapisało wynik wyceny i przeszło etap rezerwacji; nowy błąd dotyczy etapu otwarcia płatności i wymaga osobnego sprawdzenia. Nie ponawiać powyższego SQL ani nie usuwać referencji dostawcy.

Przygotowano tylko do odczytu `scripts/biledo-tst/diagnose-payment.py`: podaje, czy plik runtime wskazuje sandbox TPay i zawiera dane autoryzacji, oraz ograniczone metadane logów prób płatności. Nie drukuje wartości danych autoryzacji, treści żądań/odpowiedzi TPay, kodów biletów ani danych kupującego. Stan efektywnej konfiguracji wymaga interpretacji wraz z wynikiem — brak nadpisania runtime może oznaczać użycie wartości wbudowanej w WAR.

## Dodatkowe terminy i zwrot

Na prośbę operatora przez Helpdesk ręcznie zaimportowano do istniejącej oferty HP 644 dwa dodatkowe warianty biletu normalnego: **4 grudnia 2026 o 09:30 i 10:00 Europe/Warsaw**. Pozostawiono dotychczasową cenę detaliczną tej oferty **11 PLN**. Dla obu wariantów potwierdzono zapis, włączenie i „Zapisano ustawienia wariantu”; nie utworzono nowych partnerów, obiektów ani ofert. Publikacja istniejącej oferty była już aktywna.

Po cyklu synchronizacji o 15:00 odczyt publicznego `available-tickets` potwierdził trzy opcje 4 grudnia: 09:00, 09:30 i 10:00 po 1100 groszy. W świeżo otwartej stronie WP oferty 644 potwierdzono wszystkie trzy terminy w formularzu. Po wybraniu nowego terminu 10:00 i pobraniu dostępności przycisk płatności był aktywny. Nie wpisywano danych kupującego, nie zaznaczano regulaminu ani nie składano nowego zamówienia.

Zwrot zamówienia 785 nie jest obecnie dostępny: brak zarejestrowanej wpłaty i wydanych biletów, a obsługa zwrotu wymaga opłaconego zamówienia oraz aktywnego biletu dostawcy. Nie wysyłano zgłoszenia zwrotu ani żądania zwrotu płatności.

## Kolejna próba i adres TPay

Operator poprosił o pozostawienie zamówienia 785 bez dalszych zmian i samodzielnie wykonał kolejny zakup. W Helpdesku sprawdzono referencję HP `6660ea0c-9a7e-4cd8-8ffb-f6bc3ab1d115`: `REVIEW / PROVIDER_ERROR_OPEN_PAYMENT`, z zapisaną referencją Biledo `71f50764-0556-4499-bd26-b77c2b07568b`, oczekującą wpłatą i bez wydanych biletów. Nie ponawiano żadnej operacji tego zamówienia.

Odczyt konfiguracji przekazany przez operatora zawierał `tpay.apiUrl=https\://openapi.sandbox.tpay.com`. Jest to prawidłowy zapis URL w Java Properties; samo wskazanie domeny nie wyjaśnia błędu. Diagnostykę rozszerzono na kolejne zamówienia oraz kody HTTP endpointu OAuth i tworzenia transakcji, nazwy klas wyjątków i wybrane ramki stosu kodu płatności. Treści komunikatów wyjątków i żądań/odpowiedzi pozostają pominięte. Metadane ogólne mogą pochodzić także z innych operacji w nazwanym kontenerze TST; nie należy przypisywać ich automatycznie do jednego zamówienia.

## Korekta identyfikacji środowiska w skrypcie diagnostycznym

Pierwsze wykonanie skryptu przez operatora zatrzymało się na wymaganiu `jakarta.persistence.jdbc.database=hellopoland_tst` w pliku runtime. To nadpisanie nie musi zawierać wszystkich ustawień bazy, dlatego brak klucza nie dowodzi innego środowiska.

Rewizja `20261203-r2` sprawdza metadane Docker: dokładną nazwę `/hello_poland_tst` oraz pojedynczy mount tylko do odczytu z `/srv/hpl/tst/config/hpl-tst.config.properties` do oczekiwanego `local.runtime.properties`. Nie odczytuje całego środowiska kontenera ani nie łączy się z bazą. Klucz bazy może być pominięty; jawna inna wartość nadal zatrzymuje skrypt. Testy obejmują brak i obecność klucza bazy, inne środowisko, niewłaściwy lub zapisywalny mount oraz pomijanie danych prywatnych w wyjściu.

Do uruchomienia wystarczy ponownie skopiować sam `upload_tmp/diagnose-biledo-payment-tst.py` z katalogu głównego workspace do serwerowego `~/tmp`. Backend i WordPress nie wymagają wdrożenia dla tej korekty narzędzia. Skrypt nie tworzy ani nie ponawia zamówienia lub płatności.

## HTTP 403 autoryzacji TPay i test formatu żądania

Operator uruchomił diagnostykę r2. Potwierdziła poprawny sandbox URL oraz obecność obu danych dostępowych w runtime. Zamówienia HP 785 i 786 miały po jednej pozycji i kwotę 1100 groszy. Wyjątki wskazują `TPayClient.login`, odpowiedź HTTP **403** z `/oauth/auth` i `JsonParseException`; nie powstało potwierdzone przekierowanie do TPay. Nie ujawniano danych kupującego ani kluczy. Zamówienia 785 pozostawiono bez zmian zgodnie z poleceniem operatora.

Sprawdzono [oficjalną dokumentację autoryzacji](https://docs-api.tpay.com/en/first-steps/authorization/) oraz [środowisk TPay](https://docs-api.tpay.com/en/first-steps/environments/). Dokumentacja opisuje POST `application/x-www-form-urlencoded` z `client_id` i `client_secret`; kod używa pustego POST i nagłówka Basic. Sama różnica nie dowodzi jeszcze przyczyny 403 — należy odróżnić odrzucenie danych od odpowiedzi bramy lub blokady połączenia.

Rewizja skryptu `20261203-r3` dodaje jawny tryb `--probe-oauth`. Wykonuje dwa ograniczone czasowo żądania wyłącznie do `https://openapi.sandbox.tpay.com/oauth/auth`: zgodne z dotychczasowym Basic oraz opisanym w dokumentacji formularzem. Uruchamia kod Java z JDK tego samego kontenera i wczytuje plik przez Java Properties, tak jak backend. Wymaga zweryfikowanego kontenera i mountu TST oraz sandbox URL. Nie przekazuje kluczy w argumentach procesu, nie podąża za przekierowaniami i nie wypisuje treści odpowiedzi ani tokenów. Pokazuje status, protokół, rodzaj treści, obecność pola tokenu i wskazówki odpowiedzi blokującej. Nie tworzy zamówienia, transakcji, zwrotu ani `payoff`.

Lokalnie sprawdzono testy diagnostyki z atrapą Dockera, kodowanie formularza ze znakami specjalnymi, klasyfikację odpowiedzi i pomijanie prywatnych danych w rzeczywistym Java 21. Nie wykonywano żądań autoryzacji TPay z komputera lokalnego; wynik próby z serwera pozostaje do odczytu. Następny krok dla operatora:

```bash
python3 ~/tmp/diagnose-biledo-payment-tst.py --probe-oauth
```

## Korekta uruchomienia próby OAuth — r4

Operator uruchomił r3 z `--probe-oauth`, ale po sprawdzeniu konfiguracji otrzymał `Cannot read the named TST container; raw output omitted`. Poprzedni wrapper przypisywał dowolny niezerowy kod wyjścia do odczytu kontenera, również przy uruchamianiu Javy. Nie otrzymano metadanych odpowiedzi OAuth; dokładna przyczyna błędu startu na serwerze pozostaje niepotwierdzona.

Rewizja `20261203-r4` zastępuje uruchamianie źródła z `/dev/stdin` zwykłym plikiem tymczasowym w kontenerze. Plik zawiera wyłącznie stały kod, ma ograniczone prawa i jest usuwany przez `trap`. Najpierw wykonywany jest test programu bez połączenia z API (`OAUTH_PROBE_SELF_TEST: OK`), następnie porównanie dwóch formatów OAuth. Błędy startu mają osobną kategorię i kod wyjścia; surowe wyjście procesu nadal jest pomijane.

Lokalnie przeszło osiem testów diagnostyki, w tym kontrola bezpiecznego błędu Javy. Rzeczywiste uruchomienie tego samego wrappera w Bash i Java 21 potwierdziło test programu oraz dojście do odczytu konfiguracji; brak lokalnego pliku kontenera zatrzymał program przed jakimkolwiek połączeniem OAuth. Nie potwierdza to jeszcze działania na TST ani rozwiązania HTTP 403. Do podmiany jest wyłącznie skrypt diagnostyczny w `~/tmp`; backend i WP nie wymagają wdrożenia dla r4.
