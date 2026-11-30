# Lista ofert Helpdesku — HTTP 403 na TST

Uzupełnienie 2.0.20.34: log dostarczony później wykazał blokadę odziedziczonego `getPortal`. Samo ustawienie na klasie potomnej nie wystarczało dla takich metod, a pierwotny test metadanych niewłaściwie modelował dziedziczenie. [Opis poprawki i rozdzielenia pul HT od wariantów zewnętrznych](2026-11-30-pule-ht-a-warianty-zewnetrzne.md).

## Zgłoszenie i diagnoza

Po wdrożeniu Biledo `GET /v1/helpdesk/sight-events` zwracał 403 mimo ponownego logowania, podczas gdy partnerzy i obiekty działały. Sam status nie identyfikuje odrzuconej metody; nie odczytywano logów serwera. W lokalnym kodzie znaleziono konkretną regresję odpowiadającą temu objawowi.

Commit `55952add` dodał `@RolesAllowed({"root", "admin"})` do `SightEventService.createExternalDraft`. Wcześniej ta klasa nie miała adnotacji uprawnień. Dodanie jednej zabezpieczonej metody zmienia interpretację pozostałych metod EJB: przy standardowej konfiguracji WildFly 34 metody bez jawnych uprawnień są blokowane jak `@DenyAll`, także dla administratora. Lista Helpdesku przechodzi przez `SightEventServiceHelpdeskAPI.list` do takiej metody `SightEventService.getList`. Partnerzy i obiekty korzystają z innych serwisów.

Potwierdzenie reguły serwera: [WildFly 34 Developer Guide, 9.13.3](https://docs.wildfly.org/34/Developer_Guide.html).

## Poprawka — backend 2.0.20.31

Dodano `@PermitAll` na wewnętrznej klasie EJB `SightEventService`, przywracając domyślne zachowanie jej istniejących metod sprzed integracji. Metoda `createExternalDraft` nadal ma własne `@RolesAllowed` root/admin, które ma pierwszeństwo przed ustawieniem klasy. Nie zmieniono adnotacji API Helpdesku, API partnera ani reguł zakresu `HelpdeskAccessService`. Serwis nie jest nowym publicznym endpointem HTTP. Nie zmieniano globalnej konfiguracji zabezpieczeń WildFly ani mechanizmu JWT.

Test kontraktu uprawnień obejmuje dostęp do wewnętrznego listowania, szczegółów i odziedziczonych metod, publiczny odczyt marketu, ograniczenie API partnera, role listy Helpdesku oraz odmowę importu dla ról nieadministracyjnych. To test metadanych deklaratywnych; zwykłe wywołania Java w testach jednostkowych nie uruchamiają interceptorów kontenera EJB. Odbiór HTTP pozostaje do wykonania po wdrożeniu na TST.

## Wdrożenie i odbiór

1. Przebudować i wdrożyć tylko backend HP 2.0.20.31 z `codex/biledo-integration`, profilem TST.
2. Ponowić listę Oferty w Helpdesku na tym samym koncie, na którym działają Partnerzy/Obiekty; oczekiwany status GET to 200.

Poprawka nie wymaga nowej migracji, nowej paczki WP ani przebudowy Helpdesku. WAR i wdrożenie wykonuje użytkownik. Nie wykonano operacji na serwerze TST i nie potwierdzono jeszcze wyniku HTTP po poprawce.

Wynik lokalny: `mvn -o -P tst -Dtest=SightEventServiceSecurityTest,SightEventServiceTest,SightEventLocationTest,PromotedSightEventListingTest,ExternalOfferDraftsTest,ExternalCatalogConflictsTest test` — 26 testów, zero błędów i pominięć; kompilacja na JDK 21. Nie uruchamiano tych testów w rzeczywistym kontenerze WildFly.
