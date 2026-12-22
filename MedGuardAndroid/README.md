# MedGuard AI — Application Android (Java)

Application mobile Android (Java, Material Components, Min SDK 26) connectée au backend FastAPI `medguard-backend`.

## Structure

```text
MedGuardAndroid/
├── app/
│   ├── build.gradle
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/medguard/ai/
│       │   ├── MainActivity.java
│       │   ├── model/AnalysisResponse.java
│       │   ├── network/MedGuardApi.java
│       │   ├── network/RetrofitClient.java
│       │   ├── notifications/AlarmScheduler.java
│       │   ├── notifications/ReminderReceiver.java
│       │   └── ui/{AlertAdapter,MedicationAdapter,ScheduleAdapter}.java
│       └── res/
│           ├── layout/{activity_main,item_alert,item_medication,item_schedule,dialog_edit_medication}.xml
│           ├── values/{colors,strings,themes}.xml
│           └── xml/file_paths.xml
├── build.gradle
├── gradle.properties
└── settings.gradle
```

## Démarrage rapide

1. Lancer le backend Python sur la machine hôte :
   ```bash
   cd medguard-backend
   uvicorn app.main:app --host 0.0.0.0 --port 8000
   ```
2. Ouvrir le dossier `MedGuardAndroid/` dans **Android Studio** (Gradle Sync automatique).
3. Lancer l'application sur l'émulateur Android (`http://10.0.2.2:8000/` pointe automatiquement vers `localhost:8000` de votre PC).
   - Pour un téléphone physique sur le même Wi-Fi, remplacez `BASE_URL` dans `MedGuardApi.java` par `http://<IP_LOCALE_PC>:8000/`.
