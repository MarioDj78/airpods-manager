# Pods Manager

App Android per gestire le AirPods senza l'app Apple.

## Cosa fa
- Batteria di cuffia sinistra, destra e custodia (a scatti del 10%), con stato di carica
- Rilevamento in-ear: pausa automatica quando togli le cuffie e ripresa quando le rimetti
- Notifica fissa con le percentuali sempre visibili
- Avviso quando una cuffia scende al 20%
- Avvio automatico all'accensione del telefono

Funziona su qualsiasi Android 8.0+ senza root: legge il segnale Bluetooth LE che le AirPods trasmettono di continuo.

## Installazione
1. Vai su **Releases** (a destra nella pagina del repository) e scarica `PodsManager.apk` dal telefono.
2. Aprilo e consenti l'installazione da questa fonte quando richiesto.
3. Apri l'app e concedi il permesso "Dispositivi nelle vicinanze" e le notifiche.
4. Premi **Disattiva ottimizzazione batteria**. Su Realme, in Impostazioni → App → Pods Manager, attiva anche l'avvio automatico e l'attività in background.

## Compilazione
Ogni modifica sul ramo `main` viene compilata da GitHub Actions, che pubblica una nuova release con l'APK.
