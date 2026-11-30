# Biledo: widoczność na WP i dane katalogowe — 30.11.2026

## Kontekst TST

Użytkownik powiązał obiekt Muzeum z obiektem HP, ale nie opublikował oferty. Strona pokazywana na zrzucie to obiekt/atrakcja, którego szablon generuje przyciski zakupu z listy `sightEvents`. Powiązanie obiektu nie importuje automatycznie wydarzeń i nie publikuje oferty. Operator nadal musi zapisać wariant, podać cenę detaliczną, włączyć wariant, zapisać ustawienia i zatwierdzić publikację oferty w opublikowanym obiekcie HP.

Niezależnie znaleziono błąd kodu: publiczne API po pobraniu ofert wywoływało `isAvailable(dto, null, null)`, które akceptuje wyłącznie pule HelloTicket. Poprawna oferta Biledo bez puli HT mogła przez to zniknąć z listy ofert, wyników wyszukiwania i szczegółów obiektu.

## Backend 2.0.20.33

Dodano wspólny, zbiorczy filtr publicznego katalogu oparty o dostawcę zapisanego przy encji oferty. Oferta HT nadal przechodzi ten sam test widocznych pul. Oferta zewnętrzna korzysta z `ExternalOfferOptions.minimumPrices`: wariant musi być włączony, przyszły, zgodny z dostawcą oferty, ze świeżym stanem AVAILABLE; adapter musi dopuszczać dane środowisko. Oferta i obiekt muszą spełniać warunki publikacji i dostępności. Dostawca nie jest zgadywany po braku puli HT. Wspierany jest dowolny kod dostawcy z odpowiednim adapterem.

Filtr ustala cenę detaliczną zewnętrznej oferty i nie przenosi do niej rabatu HT. Odczyt jest zbiorczy, bez żądania na każdy wiersz i bez odpytania API dostawcy przy każdym wejściu na WP. Zakres dat dla zewnętrznych cen uwzględnia cały końcowy dzień w Europe/Warsaw. Dotychczasowe sprawdzanie dat pul HT pozostaje bez zmian. Nie tworzymy sztucznych pul HT dla Biledo. Objęto zwykłą listę ofert, wyszukiwanie, listę ofert w obiekcie i wycenę pojedynczej oferty.

## Dane rzeczywiście dostępne w sandboxie

Odczytano aktualne [OpenAPI Biledo](https://api.b2b.sandbox.biledo.com/shop/v1/api/doc) oraz katalog wskazanego partnera `58712e47-9ece-4886-979c-d4c4860edc9d` przy użyciu wcześniej przekazanych danych dostępowych. Wykonano tylko pobranie tokena oraz GET dokumentacji, miejsc i wydarzeń; nie składano zamówień, nie publikowano i nie zmieniano danych HP.

Oba miejsca, „Budynek główny” (`f0f01cbf-17f5-4a89-bb79-1b359ee28553`) i „Budynek wystaw czasowych” (`dc07fad6-7c87-42f0-af67-8d265c2a552c`), zwróciły puste `city`, `address` i `desc`. Cztery wydarzenia tego partnera również miały pusty `desc`. Schemat miejsc udostępnia nazwę, miasto, adres i opis; bieżący odczyt nie zawierał telefonu, zdjęć, współrzędnych ani godzin otwarcia. Partner w tym API ma nazwę i status, bez adresu i danych kontaktowych. Nie należy dopisywać danych rzeczywistego muzeum z internetu do rekordów testowych na podstawie samej nazwy.

Import zachowuje `desc` w odpowiedzi katalogowej. Nowy obiekt HP otrzymuje dostępne `city`, `address` i `desc`; nowa oferta robocza otrzymuje dostępny opis wydarzenia, odczytany z weryfikacją identyfikatora wydarzenia i jego partnera. Adres nowej oferty nadal pochodzi z przypisanego obiektu HP. Brak opisu pozostaje brakiem danych, a nie kopią nazwy. Podpięcie istniejącego obiektu lub dodanie wariantu do istniejącej oferty nie nadpisuje jej ręcznej treści. Nie ma automatycznego aktualizowania już zaimportowanych rekordów.

Tekst opisu jest kodowany jako bezpieczna treść HTML (znaki specjalne i zachowanie nowych linii), aby szablony publiczne nie wykonywały kodu dostawcy. Przekroczenie 2500 znaków po kodowaniu jest wyjaśniane operacyjnie; nie ucinamy opisu po cichu. Nie zmieniono zakresów uprawnień importu.

## Helpdesk 1.6.13

Przy dopasowaniu obiektu i po odczytaniu zapisanego powiązania pokazujemy adres z Biledo albo jawny brak danych oraz dostępność opisu. Operator widzi, że brakujące informacje może uzupełnić w edycji obiektu HP. Krok zapisu oferty informuje o dostępności/braku opisu wydarzenia. Nie pokazujemy pustego pola jako rzekomo pobranego pełnego adresu.

## Wdrożenie i granice weryfikacji

Kolejność: backend HP 2.0.20.33, następnie Helpdesk 1.6.13 — oba na `codex/biledo-integration`. Bez nowej migracji i bez nowej paczki WP. Backend zawiera wcześniejsze poprawki 403 i filtrowania obiektów do powiązanego partnera. WAR i paczkę Helpdesku przygotowuje użytkownik.

Sprawdzono lokalnie publiczne ścieżki listy, obiektu i wyszukiwarki z jednoczesnymi ofertami HT/Biledo, obsługę kolejnego dostawcy, wykluczenie oferty niewłączonej/niedostępnej/nieopublikowanej, zachowanie zasad HT, granice dat/DST, import opisów i zachowanie treści istniejących rekordów oraz komunikaty Helpdesku. Nie potwierdzono jeszcze zakupów ani widoczności konkretnej oferty na wdrożonym TST po tej poprawce. Brak publikacji zgłoszony przez użytkownika pozostaje odrębnym warunkiem widoczności.

Wynik końcowy: 105 testów backendu i 84 testy Helpdesku przeszły bez błędów; ESLint zmienionych komponentów również. W lokalnym Chromium z zastępczym API sprawdzono komunikaty brakującego adresu/opisu dla powiązanego obiektu oraz brak opisu wydarzenia. Przy szerokości 390 px nie wystąpiło poziome przepełnienie. Podglądy są w nadrzędnym `output/biledo-source-details/`; dane i terminy tego podglądu są testowe, nie pochodzą z TST.
