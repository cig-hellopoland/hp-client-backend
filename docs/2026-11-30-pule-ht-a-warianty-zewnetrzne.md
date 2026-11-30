# Pule HT a warianty dostawców zewnętrznych — 30.11.2026

## Zgłoszenie i ustalenia

Operator otworzył formularz „Dodaj pulę produktów” dla oferty Biledo. POST `/helpdesk/ticket-pool-definitions` zwrócił 409 z ogólnym `ExternalSystemException` / 9020. Kod tego endpointu korzysta wyłącznie z HelloTicket: zamienia ID oferty HP na `hptId` i wysyła żądanie do HT. Brakowało sprawdzenia dostawcy. Oferty zewnętrzne nie potrzebują sztucznych pul HT — mają `ExternalTicketOption`, utworzone po ręcznym wyborze terminu i biletu w integracji. Samo powiązanie partnera lub obiektu nie tworzy wariantów i nie publikuje oferty.

Przekazany log z 16:32 pokazuje inny, konkretny problem: `SightEventAvailableScheduler` nie może się skonstruować, ponieważ wywołanie `SightEventService.getPortal(String)` jest blokowane przez `EJBAccessException` / WFLYEJB0364. Jest to zadanie dostępności HT, a nie tworzenia pul. Log nie zawiera stosu zgłoszonego POST — nie identyfikuje dokładnej odpowiedzi HT, która doprowadziła do 9020. Nie wykonano odczytu logów serwera ani zmian TST.

## Backend 2.0.20.34

Po odczytaniu i sprawdzeniu dostępu do oferty `TicketPoolDefinitionService.add` odrzuca każdy jawny kod dostawcy inny niż `HELLOTICKET`, zanim zmieni DTO lub wywoła HT. Zwraca lokalny konflikt z wyjaśnieniem, aby użyć integracji. Także oferta HT bez dodatniego `hptId` jest odrzucana lokalnie. Zachowano ścieżkę HT i obsługę starych ofert bez kodu, jeśli mają prawidłowe powiązanie HT. Nie zmieniono operacji aktualizacji/usuwania istniejących pul HT ani uprawnień ich API.

W `SightEventService` jawnie zadeklarowano nadpisania `getPortal`, `getLoggedUser`, `getLoggedPartner`, `getHelpdeskHptToken` i `getHelpdeskHptSubject`, każde z `@PermitAll`, delegujące do dotychczasowej implementacji. Wcześniejsze `@PermitAll` wyłącznie na klasie z wersji 2.0.20.31 nie obejmowało prawidłowo metod zadeklarowanych w nieoznaczonej nadklasie. Zgodnie z [regułami uprawnień metod EJB i dziedziczenia](https://jakarta.ee/specifications/enterprise-beans/4.0/jakarta-enterprise-beans-spec-core-4.0.html) metody odziedziczone zachowują uprawnienia ustalane w klasie, która je definiuje. Nie zmieniono wspólnego `ServiceSuperclass`, konfiguracji zabezpieczeń WildFly, granic REST ani ograniczenia `createExternalDraft` do root/admin.

Poprawiono również test metadanych: wcześniejszy pomocnik błędnie stosował ustawienie klasy potomnej do metod odziedziczonych, dlatego nie wykrył tego przypadku. Nowy test wymaga jawnych nadpisań na właściwym EJB oraz sprawdza kontrprzykład samej adnotacji na klasie potomnej. Nie jest to test uruchomiony w kontenerze WildFly.

## Helpdesk 1.6.14

Zakładka oferty nosi nazwę „Terminy i bilety”. Odczytuje rzeczywistego dostawcę oferty przez istniejący, ograniczony zakresem dostępu endpoint `/catalog/providers/offers`. Formularz pul jest dostępny wyłącznie po potwierdzeniu `HELLOTICKET`, z zachowaniem dotychczasowych ograniczeń ról. Biledo i kolejni dostawcy otrzymują opis importowania wariantów; dla Biledo dodano odnośnik do jego integracji i ID bieżącej oferty HP. Nadal trzeba ręcznie dodać wariant do właściwej oferty, ustawić cenę detaliczną, włączyć wariant oraz zatwierdzić publikację. Nie dodano automatycznego importu.

Przy ładowaniu, błędzie lub braku dostawcy formularz HT nie pojawia się. Można ponowić odczyt metadanych. Zmiana oferty natychmiast usuwa formularz poprzedniej oferty, zanim wróci odpowiedź nowego odczytu. Dostawcy są rozróżniani po kodach; nazwy pochodzą ze słownika. Nie wnioskujemy o dostawcy z powiązania partnera/obiektu ani z braku pul.

## Testy i wdrożenie

Lokalnie przeszły 32 testy backendu oraz 27 testów Helpdesku i ESLint zmienionych komponentów. Sprawdzono blokadę wywołań HT dla Biledo i trzeciego dostawcy nawet przy pozostałym `hptId`, brak mapowania, zachowanie ścieżki HT, uprawnienia metod, widoczność mieszanego katalogu HT/Biledo oraz blokadę formularza przy błędnych/niepełnych metadanych i zmianie oferty.

Kolejność wdrożenia: backend HP 2.0.20.34, następnie Helpdesk 1.6.14, oba z `codex/biledo-integration`. Bez nowej migracji i zmiany WP. Użytkownik przygotowuje WAR i paczkę Helpdesku. Po wdrożeniu trzeba potwierdzić uruchomienie zadania HT bez WFLYEJB0364 oraz widok „Terminy i bilety” konkretnej oferty na TST. Nie wykonano tych odbiorów zdalnie.
