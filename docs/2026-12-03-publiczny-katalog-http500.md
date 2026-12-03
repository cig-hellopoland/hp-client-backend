# HTTP 500 w publicznym katalogu TST

Backend 2.0.20.38, branch `codex/biledo-integration`.
Poprawkę wdrożył użytkownik na TST. Publiczny odbiór opisany na końcu dokumentu potwierdził ustąpienie obu odtwarzanych błędów; nie obejmuje zakupu ani zwrotu.

## Zaobserwowane zachowanie

3 grudnia 2026, około 10:25–10:31 Europe/Warsaw, publiczne API TST odpowiadało:

- `GET /v1/market/sights` bez nagłówka języka — HTTP 500, także dla filtra miasta bez wyników i dla Warszawy;
- `POST /v1/market/sight-events/personalized?count=6` z `{"sameCategorySightEventIds":[591]}` — HTTP 500 z treścią `java.lang.UnsupportedOperationException`;
- ta sama personalizacja dla oferty 640 — HTTP 200;
- zwykła lista ofert, oferty promowane i wyszukiwarka — HTTP 200.

Wysłanie pustego kontekstu personalizacji zwracało HTTP 409 zgodnie z dotychczasową walidacją; nie należy traktować tego jako tego samego błędu. Odczyty publicznego katalogu nie tworzyły zamówień ani płatności.

Log przesłany przez użytkownika z 11:01 Europe/Warsaw potwierdził `ImmutableCollections$AbstractImmutableCollection.addAll` w `SightEventServiceMarketAPI.getPersonalized`, linia 169. Poprzedzający odczyt HT zakończył się HTTP 200. W tym samym skrypcie katalog obiektów z `Content-Language: pl-PL` odpowiadał HTTP 200. Porównanie publicznych wywołań `curl` potwierdziło: identyczny pusty filtr miasta daje HTTP 500 bez nagłówka języka i HTTP 200 z tym nagłówkiem. W początkowej próbie PowerShell przekazanie `Content-Language` jako nagłówka GET nie oznaczało jego faktycznego wysłania; diagnostykę uściślono na podstawie rzeczywistych żądań curl i logu.

## Przyczyny odtworzone w kodzie

`PartnerUserAccessService.filterAllowedSights()` dla gościa zwraca `List.copyOf(...)`. `SightService.getList()` próbował następnie sortować tę listę przez `Collections.sort()`. W ścieżce bez tłumaczenia niemodyfikowalna lista rzuca `UnsupportedOperationException`, również gdy jest pusta. Poprawka tworzy lokalną kopię po zastosowaniu zakresu dostępu, przed sortowaniem. Wynik filtrowania uprawnień pozostaje ten sam. Ścieżka z tłumaczeniem tworzyła już własną listę i nie wywoływała tego błędu. Odczytowy `scripts/diagnose-public-catalog-tst.sh` porównuje obie wersje żądania i personalizację, a następnie wypisuje ograniczony, filtrowany fragment logu kontenera TST.

`SightEventService.filterAvailableOnPortal()` dla pustych danych zwraca `List.of()`. Personalizacja dopisywała do zwróconego wyniku propozycje uzupełniające przez `pc.items.addAll(...)`. Poprawka tworzy własną listę przed uzupełnieniem. Zachowano wykluczenia oglądanych ofert, rozmiar brakującej części oraz dotychczasowe warunki widoczności i dostępności HT/Biledo. Nie przywracamy do sprzedaży ofert odfiltrowanych przez te warunki.

Testy regresji odtworzyły obie awarie przed poprawką: cztery przypadki zakończyły się `UnsupportedOperationException`, a kompletny wynik personalizacji przeszedł bez błędu. Obejmują sortowanie katalogu, pusty filtr, pustą i częściową niemodyfikowalną listę personalizacji oraz komplet propozycji niewymagający uzupełnienia. Są to lokalne testy przyczyn, a nie potwierdzenie kodu uruchomionego na TST.

Po poprawce przeszły **44 różne testy** katalogu obiektów, personalizacji, widoczności ofert HT/Biledo, wyszukiwania, ofert promowanych i uprawnień (`mvn -o -P tst test`: 43 testy w ośmiu klasach, następnie 6 testów w dwóch klasach po dodaniu przypadku tłumaczenia). Nie uruchamiano migracji ani operacji finansowych. Skrypt diagnostyczny przeszedł lokalną kontrolę składni Bash. Pierwszą wersję wykonał użytkownik na TST; kolejna dodaje jawny odczyt bez języka.

## Wdrożenie i odbiór

Do wdrożenia jest wyłącznie backend **2.0.20.38**. Bez zmian WP, Helpdesku, konfiguracji i nowych migracji SQL.

Po wdrożeniu należy ponownie sprawdzić publiczną listę obiektów, filtr bez wyników i personalizację dla oferty 591, a następnie sekcję „Wybrane dla Ciebie” na WP. Dopiero rzeczywiste odpowiedzi po wdrożeniu potwierdzą ustąpienie błędu na TST. Widoczność konkretnej oferty Biledo wymaga osobnego sprawdzenia jej publikacji i aktywnych przyszłych wariantów.

## Odbiór TST po wdrożeniu — 3 grudnia 2026

Po potwierdzeniu wdrożenia przez użytkownika, około 12:01 Europe/Warsaw, ponowiono publiczne odczyty:

- `GET /v1/market/sights` bez języka: **HTTP 200**, 276 obiektów;
- ten sam odczyt z `Content-Language: pl-PL`: **HTTP 200**, 276 obiektów;
- pusty filtr miasta bez języka: **HTTP 200**, poprawna pusta tablica `items`;
- personalizacja dla `sameCategorySightEventIds=[591]`: **HTTP 200**, sześć propozycji, bez wykluczonej oferty 591;
- przeglądarka na `https://t1.hello-poland.pl/`: personalizacja **HTTP 200**, sekcja „Wybrane dla Ciebie” zawiera sześć kart ofert zamiast pozostawać w stanie ładowania. Nie stwierdzono ponownie HTTP 500 w sprawdzanych ścieżkach.

Publiczny odczyt obiektu 341 „Budynek wystaw czasowych” również zwrócił HTTP 200. Tablica `sightEvents` jest pusta — nie potwierdza to braku ofert w bazie, ale oznacza brak ofert zwróconych do zakupu na publicznej stronie tego obiektu. Publikacja i dostępne przyszłe warianty Biledo pozostają osobnym tematem do sprawdzenia. W odbiorze nie tworzono zamówień, płatności ani zwrotów.
