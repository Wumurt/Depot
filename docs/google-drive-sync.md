# Google Диск для Depot

Откройте **Настройки → Google Диск**, выберите Google-аккаунт, введите фразу шифрования от 12 символов и нажмите **Подключить Google Диск**. Подтвердите доступ к данным приложения. На всех устройствах используйте один аккаунт и одну фразу.

Depot сохраняет зашифрованные снимки в скрытой папке приложения на Google Диске и объединяет их при синхронизации. Cloud Console настраивается один раз для подписи APK. На устройстве нужны Google Play services. [Авторизация Android](https://developer.android.com/identity/authorization) · [Данные приложений на Google Диске](https://developers.google.com/workspace/drive/api/guides/appdata)

## 1. Включите Google Drive API

1. Создайте проект `Depot` или выберите существующий. [Google Cloud Console](https://console.cloud.google.com/)
2. В выбранном проекте откройте страницу **Google Drive API** и нажмите **Enable**. [Страница Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com)

## 2. Настройте согласие и доступ

1. В разделе **Google Auth platform → Branding** нажмите **Get started**. Укажите название приложения `Depot`, адрес поддержки и контактный адрес. Для личного Google-аккаунта выберите аудиторию **External**. [Настройка экрана согласия](https://developers.google.com/workspace/guides/configure-oauth-consent)
2. В режиме **Testing** откройте **Audience → Test users → Add users**. Добавьте Google-аккаунт, которым будете пользоваться на обоих устройствах.
3. В **Data Access → Add or Remove Scopes** добавьте `https://www.googleapis.com/auth/drive.appdata`. Это разрешение даёт Depot доступ к собственной скрытой папке на Google Диске, где будут храниться зашифрованные данные приложения. [Данные приложения на Google Диске](https://developers.google.com/workspace/drive/api/guides/appdata)

## 3. Зарегистрируйте Android OAuth-клиент

Откройте **Google Auth platform → Clients → Create client** и заполните поля. [Создание OAuth-клиента для Android](https://developers.google.com/workspace/guides/create-credentials#android)

| Поле | Значение |
| --- | --- |
| Application type | Android |
| Name | Depot Android |
| Package name | `ru.depot` |
| SHA-1 certificate fingerprint | `73:AD:D9:EA:3C:88:46:ED:08:68:21:41:B7:58:19:33:A9:8B:B7:AD` |

Указанный SHA‑1 соответствует ключу, которым подписаны распространяемые сборки Depot. Для сборки с другим ключом зарегистрируйте её отпечаток в том же проекте. Команда выведет строку `certificate SHA-1 digest`. [Проверка подписи APK](https://developer.android.com/tools/apksigner)

```bash
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs путь/к/depot.apk
```

Нажмите **Create**. Google сопоставляет Android-клиент по имени пакета и подписи APK.

## 4. Проверьте синхронизацию на двух устройствах

1. Подключите аккаунт с одной фразой шифрования на обоих устройствах.
2. Создайте тестовый актив на первом устройстве и нажмите **Синхронизировать сейчас** на обоих.
3. Измените актив на втором устройстве и повторите синхронизацию. Проверьте изменение на первом.
