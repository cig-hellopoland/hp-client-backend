# Wznowienie zamówienia 785 na TST

Operator potwierdził wdrożenie backendu z poprawką dokładności czasu blokad. Ponowny odczyt przez Helpdesk nadal wskazał `REVIEW / WORK_INTERRUPTED`, brak numeru Biledo oraz oczekiwanie na wpłatę. Wcześniejszy odczyt SQL operatora potwierdził brak kwoty B2B i `paid_at`.

Poniższy SQL jest przygotowany **wyłącznie dla TST, zamówienia 785 i biletu na 4 grudnia 2026 o 09:00**. Nie uruchomiono go na serwerze. Przywraca istniejące zamówienie do etapu wyceny; normalny worker może następnie utworzyć rezerwację w sandboxie Biledo i transakcję płatniczą. SQL nie pobiera pieniędzy ani nie wykonuje `payoff`.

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
