# Bilety zewnętrzne na TST w HP 2.0.20.48

- Dla wystawionego biletu zewnętrznego, w tym Biledo, wysyłam kupującemu link do biletu na adres z zamówienia. Stosuję tę samą regułę przy automatycznej wysyłce i ponowieniu z Helpdesku.
- Adres z `mail.redirect.all.to` dodaję jako ukrytą kopię, jeśli różni się od adresu kupującego. Bez tej konfiguracji wysyłam tylko do kupującego. Dla pozostałych wiadomości HP, w tym informacji o zwrotach, zachowuję dotychczasowe przekierowanie na skrzynkę testową.
- Sprawdzam pojedynczy adres dla każdego odbiorcy. Wyłączone SMTP i błąd wysyłki nie zapisują nowego potwierdzenia. W logach dla biletów zapisuję informację o przyjęciu przez SMTP i numer zamówienia po zapisie wyniku. Doręczenie sprawdzam w skrzynce.

## Wdrożenie i weryfikacja

1. Zbudowałem WAR z profilem `-Ptst`. Lokalnie przeszło 311 testów z tymczasowym PostgreSQL. Adresatów sprawdziłem z atrapą transportu SMTP. Nie wysłałem prawdziwych wiadomości.
2. Na TST wdrażam backend HP przez GREEN i przełączenie. Nie zmieniam schematu, konfiguracji, HT ani Helpdesku. Używam tylko kontrolowanych adresów kupujących, bo także GREEN może obsłużyć oczekujące bilety.
3. Następnie wdrażam motyw WP C3.7 według instrukcji w `hp-wordpress/docs/2026-12-13-portal-c-tst.md`. Zmiany WP i regułę poczty można wycofać niezależnie.
4. Zamówienie 3219 ma już zapisaną próbę wysyłki. Po sprawdzeniu adresu kupującego mogę ponowić wysyłkę z Helpdesku bez ponawiania zakupu. Sprawdzam wiadomość u kupującego, link do biletu i ukrytą kopię na TST. Dla nowego zamówienia sprawdzam też automatyczną wysyłkę.
5. Jeśli muszę wycofać zmianę, przywracam poprzedni kontener HP 2.0.20.47. Wraca wtedy przekierowanie biletów zewnętrznych na TST. Wysłane już wiadomości pozostają u odbiorców.
