# Google Диск для Depot

Настройте Google Cloud один раз для всех устройств. Шаги ниже готовят проект к интеграции. Подключение в Depot станет доступно в сборке с поддержкой Google Диска.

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

Этот SHA‑1 проверен для `depot_2026-11-26_1.2.1.apk`. Если сборка подписана другим сертификатом, используйте его отпечаток. Команда выведет строку `certificate SHA-1 digest`. [Проверка подписи APK](https://developer.android.com/tools/apksigner)

```bash
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs путь/к/depot.apk
```

Нажмите **Create**. Сохраните ID проекта и **Client ID** из карточки Android-клиента.

## 4. Проверьте синхронизацию после добавления интеграции

На обоих устройствах подключите один Google-аккаунт и укажите одинаковую фразу шифрования. Создайте тестовый актив на первом устройстве и проверьте его появление на втором. Затем измените актив на втором устройстве и проверьте, что изменение появилось на первом.
