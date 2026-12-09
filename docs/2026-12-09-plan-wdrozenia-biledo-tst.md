# Biledo — komplet wdrożenia na TST, 2026-12-09

Przygotowałem komplet lokalnie, bez wdrażania na serwer. Backend i Helpdesk buduje i wdraża użytkownik. W paczce nie ma danych dostępowych, WAR ani zbudowanego Helpdesku.

## Kolejność

1. **Baza HP TST:** wykonuję dołączony `add_shared_purchase.sql`; dodaję zakup nadrzędny, jego części i powiązanie istniejących zamówień. Wcześniejsze migracje Biledo pozostają wymagane. Nie uruchamiam ponownie całego starego zestawu migracji.
2. **Konfiguracja backendu:** uzupełniam `hpl-tst.config.properties`, zachowując istniejące dane Biledo i konta TPay HP. Czas rezerwacji HT wpisuję zgodnie z rzeczywistym ustawieniem HT.
3. **Backend HP 2.0.20.41:** wdrażam wspólną płatność HP, realizację przez adaptery dostawców i raporty nowego zapisu. Zastępuje wcześniejszy plan wdrożenia backendu 2.0.20.40.
4. **Helpdesk 1.6.19:** wdrażam podgląd wspólnego zakupu oraz raporty i CSV liczące jeden zakup i jedną wpłatę. Zastępuje wcześniejszy plan wdrożenia Helpdesku 1.6.18.
5. **WP `20261208-shared-purchase-r1`:** wykonuję kontrolę, następnie instaluję dwa zmienione pliki wspólnego koszyka i formularza. Korzystam z gotowej paczki z 8 grudnia; raporty z 9 grudnia nie wymagają kolejnej zmiany WP.
6. **Odbiór TST:** sprawdzam import/publikację, zwykły i mieszany koszyk oraz raporty/CSV. Na tym etapie nie składam zamówienia ani nie uruchamiam płatności; pełny test TPay i wydania biletów wykonuję później jako osobne działanie.

## Pliki i źródła

Zawartość `upload_tmp/2026-12-09_biledo-tst-komplet/` na lokalnym komputerze kopiuję do `~/tmp` na serwerze:

- `add_shared_purchase.sql` — jedyna nowa migracja względem wcześniejszej integracji Biledo;
- `shared-checkout-tst.properties.example` — nowe ustawienia do istniejącego pliku properties, bez sekretów;
- `2026-12-08_hp-wordpress-shared-purchase-tst.tar.gz` — tylko dwa zmienione pliki WP;
- odpowiadający mu `.manifest.json`, `.tar.gz.sha256` i `deploy-shared-purchase-tst.py` — komplet instalacji WP;
- `PLAN-WDROZENIA-TST.md`, `manifest-kompletu.json`, `SHA256SUMS.txt` — lista, wersje źródeł i sumy kontrolne.

Wszystkie źródła są na `codex/biledo-integration`:

| Moduł | Wersja / commit kodu | Katalog do budowania |
| --- | --- | --- |
| Backend HP | 2.0.20.41 / `fb301d2e` | `D:\PRACA\CoIGdzie\GitHub\HelloPoland\tmp\mixed-checkout\backend` |
| Helpdesk | 1.6.19 / `803e13c` | `D:\PRACA\CoIGdzie\GitHub\HelloPoland\tmp\mixed-checkout\helpdesk` |
| WordPress | `20261208-shared-purchase-r1`, źródło manifestu `bb59c26` | `D:\PRACA\CoIGdzie\GitHub\HelloPoland\hp-wordpress` |

**Buduję backend i Helpdesk z powyższych katalogów Biledo.** Główne checkouty tych dwóch repozytoriów pozostają na develop. W linked worktree do własnego polecenia Maven dodaję `-Dmaven.gitcommitid.nativegit=true`. Dokumentacja dopisana później nie zmienia wskazanych commitów kodu wydania.

## Migracja — pierwszy krok serwerowy

Po skopiowaniu plików do `~/tmp` wykonuję:

```bash
sudo -u postgres psql -X -v ON_ERROR_STOP=1 -d hellopoland_tst -c 'SET ROLE hellopoland_tst' -f ~/tmp/add_shared_purchase.sql
```

Oczekuję zakończenia `COMMIT`. SQL jest transakcyjny, można go ponowić i pozostawia stare zamówienia bez przypisania do nowego zakupu. Jeśli polecenie zwróci błąd, nie przechodzę do wdrożenia backendu. Nie wykonuję skryptów na bazie produkcyjnej.

## Konfiguracja

Ustawienia dodaję do istniejącego hostowego pliku:

```text
/srv/hpl/tst/config/hpl-tst.config.properties
```

Nie zastępuję całego pliku przykładem. Zachowuję jego wcześniejszą kopię oraz istniejące dane `biledo.*`, `tpay.*` i pozostałe ustawienia. Plik jest już montowany jako `local.runtime.properties`; dotychczasowe `docker run` i parametr JVM pozostają właściwą drogą konfiguracji. Zmiany zaczną obowiązywać po uruchomieniu nowej wersji backendu.

Dodaję:

```properties
shared.checkout.paymentMinutes=20
shared.checkout.marginMinutes=10
```

Przed włączeniem mieszanego zakupu z HT ustalam faktyczną wartość `ticket.booked.timeToBuy` w HT i wpisuję odpowiadające jej `shared.checkout.helloticketHoldMinutes`. Przykład 40 minut jest w pliku zakomentowany celowo: wpis w HP nie wydłuża blokady HT. Bez tej wartości mieszany koszyk zawierający HT zostanie odrzucony. Rezerwacja musi pokryć okno płatności i dodatkowy margines, z uwzględnieniem czasu przygotowania.

Dla Biledo zachowuję:

```properties
biledo.environment=sandbox
biledo.enableSandboxCheckout=true
```

Klient korzysta z istniejących `biledo.clientUuid` i `biledo.clientKey`. Adres Biledo wynika ze środowiska `sandbox`: `https://api.b2b.sandbox.biledo.com/shop/v1`. Nie dodaję osobnego adresu API ani danych TPay dostawcy. Używam naszego `tpay.apiUrl=https://openapi.sandbox.tpay.com`, naszych istniejących danych OAuth oraz istniejących ustawień podpisów JWS.

`base.url` musi wskazywać publiczne API TST (`https://t1.api.hello-poland.pl/v1`); z niego powstaje nowy callback `/market/purchases/{hash}/ackPayment`. Konfiguracja sama nie usuwa wcześniejszej blokady TPay HTTP 403. Przed prawdziwym testem wpłaty potrzebne jest potwierdzenie dostępu z serwera/whitelisty.

Biledo przekazuje rzeczywisty termin ważności rezerwacji. Jeśli nie zapewnia potrzebnego okna z zapasem, backend nie otworzy TPay i zapisze zakup do sprawdzenia. Czas 30–40 minut musi być zapewniony po stronie dostawcy; nie deklaruję go samym wpisem w HP.

## WP — po backendzie i Helpdesku

Najpierw wykonuję:

```bash
cd ~/tmp
python3 deploy-shared-purchase-tst.py --check
```

Oczekuję `CHECK_OK_TST`. Kontrola sprawdza istniejący cel TST, scalenie z aktualnymi plikami oraz składnię; nie instaluje plików. Przy konflikcie nie nadpisuję pliku ręcznie ani nie omijam kontroli.

Po poprawnej kontroli wykonuję oddzielnie:

```bash
python3 ~/tmp/deploy-shared-purchase-tst.py --apply
```

Zapisuję pełną ścieżkę z `BACKUP_OK` / `DEPLOY_OK_TST`. Następnie wykonuję podane przez instalator `--verify`, używając tej konkretnej ścieżki. Weryfikacja plików publicznych nie zastępuje odbioru formularza i raportów.

Archiwum WP zawiera wyłącznie:

```text
themes/hello/assets/js/hello-clean.js
themes/hello/lib/scripts.php
```

## Odbiór i ograniczenia

- W Helpdesku sprawdzam Dashboard → „Ostatnia sprzedaż” oraz oba pobrania w „Statystykach sprzedaży”; w panelu partnera sprawdzam CSV na „Sprzedaż/Raporty”. Jeden mieszany zakup ma jeden klucz i jedną wpłatę, przy osobnych zamówieniach dostawców.
- Przy filtrowaniu tylko jednego dostawcy wartość pozycji dotyczy filtra, a pełna wpłata — całego powiązanego zakupu, zgodnie z etykietą. Raport o ograniczonym zakresie nie ujawnia kwot innych partnerów.
- Na WP sprawdzam zwykły formularz HP, wybór biletów Biledo i wspólny koszyk, kończąc przed złożeniem zamówienia. Nie rezerwuję niczego poprzez przycisk płatności w ramach tej kontroli.
- Koszyk wyłącznie HT nadal używa dotychczasowej ścieżki, również dla promocji i darmowych biletów. Koszyk zewnętrzny/mieszany blokuje kody rabatowe; raporty obsługują obydwa zapisy.

Na wypadek błędu WP korzystam z istniejącego `--rollback` i konkretnej kopii `BACKUP_OK`. Zachowuję poprzednie wersje backendu i Helpdesku. Jeśli powstały już nowe zakupy lub trwa wpłata, nie usuwam ich tabel i nie wyłączam pochopnie obsługi callbacków; najpierw wyjaśniam stan tych zakupów.

Zweryfikowałem lokalnie źródła Biledo oraz sumy i kompletność paczki. Testy implementacji przeszły wcześniej lokalnie: 40 testów raportów/wspólnego zakupu w backendzie, 45 w Helpdesku; osobno testy WP i scalania instalatora. Przygotowanie tego kompletu nie wykonuje wdrożenia, zakupu, płatności, payoff ani zwrotu i nie potwierdza działania obecnego serwera TST.

Podczas przygotowania kompletu ponownie sprawdziłem archiwum WP: dokładnie dwa zwykłe pliki, SHA-256, zgodność fragmentów z bieżącym kodem Biledo, scalenie i ponowne zastosowanie. Przeszły `node --check`, `php -l`, pięć zestawów testów WP na skrypcie z archiwum oraz sześć testów scalania instalatora. Wcześniejsze niezwiązane zmiany katalogu roboczego WP nie weszły do paczki.
