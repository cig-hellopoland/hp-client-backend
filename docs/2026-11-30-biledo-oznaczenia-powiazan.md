# Oznaczenia zapisanych powiązań na listach Biledo

Backend 2.0.20.36 i Helpdesk 1.6.16, branch `codex/biledo-integration`.

## Zachowanie

Listy partnerów, obiektów i wydarzeń Biledo pokazują stan powiązania od razu po odczytaniu strony, bez wybierania pozycji i bez konieczności wcześniejszego importu w tej samej sesji. To stan zapisanych powiązań HP, a nie podobieństwa nazw. Dotyczy zwykłego kreatora oraz importu zbiorczego.

- Zielone „Połączone z HP [ID]” wskazuje zapisane powiązanie; nazwa rekordu HP jest dostępna po najechaniu na znacznik.
- Szare „Niepołączone z HP” oznacza brak zapisanego powiązania w sprawdzonym zakresie. Podobny rekord w HP może nadal istnieć — sprawdzanie duplikatów przed importem pozostaje wymagane.
- „Połączone z HP w innym obiekcie” oznacza, że wydarzenie ma powiązanie dla innego miejsca Biledo niż aktualnie wybrane. Nie udajemy, że ofertę już powiązano w bieżącym obiekcie.
- Istniejące powiązanie do nieaktywnego/zablokowanego celu, niezgodnego dostawcy/właściciela lub niejednoznaczne powiązanie jest oznaczone „sprawdź powiązanie”. Starszy zapis bez tożsamości miejsca wymaga sprawdzenia obiektu.
- Brak lub niepoprawne metadane dają „Powiązanie HP: nie ustalono”. Przy błędzie odczytu strony pokazujemy błąd; nie wnioskujemy, że rekordu nie połączono. Nieznany wynik zapisu w imporcie zbiorczym również nie jest przedstawiany jako potwierdzony brak powiązania.

Połączone pozycje pozostają dostępne do wyboru, ponieważ służą także do dociągania nowych ofert, terminów i wariantów. Połączenie nie oznacza publikacji ani kompletnego importu wszystkich elementów. Import nadal wymaga decyzji operatora i kontroli duplikatów.

## Odczyt i odświeżanie

Istniejące GET `/helpdesk/integrations/biledo/partners`, `/partners/{partner}/venues` i `/partners/{partner}/events` dodają do każdego elementu `hpLinks`: listę `id`, `name`, `venueRef`, `requiresReview`. Zachowano pozostałe pola katalogu i paginację. Odczyt bazy jest zbiorczy dla UUID-ów strony, bez osobnego żądania dopasowania dla każdego wiersza. Nie wykonuje importu ani zapisu danych.

Usługa `ExternalCatalogStatus` jest wspólna dla kodów dostawców i wymaga root/admin, tak jak katalog Biledo. Filtruje po dostawcy i środowisku, a dla miejsc i wydarzeń również po partnerze źródłowym. Stan wydarzenia obejmuje `external_offer_link` oraz starsze `external_ticket_option`, deduplikowane po tożsamości powiązania. Dlatego oferta bez wariantów oraz wcześniej zapisane warianty pozostają widoczne jako połączone. Sprawdzana jest zgodność celu z partnerem, obiektem i dostawcą; brak publikacji sam w sobie nie jest błędem powiązania.

Usunięto oznaczenia oparte wyłącznie na `knownLinks` bieżącej sesji. Po zapisie/potwierdzeniu partnera, obiektu lub oferty odświeżana jest bieżąca strona listy. Wynik importu zbiorczego również odświeża listy. Ponowne wejście lub odświeżenie przeglądarki odczytuje stan z serwera. Odpowiedzi nadal mają `Cache-Control: no-store`. Nie dodano odpytywania cyklicznego.

## Wdrożenie

1. Backend HP 2.0.20.36 — metadane zapisanych powiązań na stronach katalogu.
2. Helpdesk 1.6.16 — znaczniki, uwzględnianie wybranego obiektu i odświeżanie po zapisie.

Bez nowej migracji i zmiany WP. Wymagana jest wcześniej przygotowana migracja `add_external_offer_catalog_links.sql` z wersji 2.0.20.35, jeśli jeszcze jej nie wykonano. Nie generowano paczek wdrożeniowych; WAR i Helpdesk przygotowuje użytkownik. Nie wdrożono na TST.

## Weryfikacja lokalna

Testy PostgreSQL wykonano w jednorazowym schemacie lokalnym: izolacja środowisk, dostawców i partnerów, powiązania miejsc, oferta bez wariantów, starsze/zdublowane warianty oraz cele wymagające sprawdzenia. Testy usługi sprawdzają pojedynczy odczyt dla strony, zachowanie paginacji, pustą stronę i niejednoznaczne cele. Testy Helpdesku obejmują znaczniki przed wyborem, nowe wejście, kolejne strony, odświeżenie po zapisie, inny obiekt, brak tożsamości starego miejsca i nieznany wynik zapisu. Nie sprawdzano wdrożonego TST ani danych produkcyjnych.

Wynik: 24 testy backendu bez pominięć, 67 testów Helpdesku oraz ESLint zmienionych komponentów przeszły. Zestaw backendu obejmował też importy, trwałe powiązania i kontrakt uprawnień, a Helpdesk — cały katalog Biledo, import zbiorczy oraz dotychczasowe panele zamówień i zwrotów.
