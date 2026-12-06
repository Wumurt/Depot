package ru.depot.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.depot.R
import ru.depot.core.*
import ru.depot.data.DepotData
import ru.depot.data.SearchResult
import ru.depot.data.newId
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Composable
internal fun PortfolioForm(portfolio: Portfolio?, addLot: Boolean, model: DepotViewModel) {
    var name by rememberSaveable { mutableStateOf(portfolio?.name.orEmpty()) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        if (addLot) Copy("Создайте портфель для новой покупки.", 14, Muted)
        Field("Название портфеля", name, { name = it; error = "" }, "Например, Долгосрочный", limit = 80)
    }
    ErrorLine(error)
    Press(if (addLot) "Продолжить к покупке" else "Сохранить портфель", Modifier.fillMaxWidth(), IconId.CHECK,
        enabled = !model.working) {
        if (name.isBlank()) error = "Введите название портфеля"
        else model.portfolio(portfolio?.id, name, addLot)
    }
    if (portfolio != null) {
        Press("Удалить портфель", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить портфель?", "Удаление доступно для пустых портфелей.", { confirm = false }) {
            confirm = false
            model.deletePortfolio(portfolio.id)
        }
    }
}

@Composable
internal fun PropertyForm(item: Property?, book: Book, defaultFx: Fx, model: DepotViewModel) {
    val customCategories = book.activePropertyCategories
    var name by rememberSaveable { mutableStateOf(item?.name.orEmpty()) }
    val categories = remember(customCategories) {
        Category.entries.filter(Category::isProperty).associate { it.name to it.title } +
            customCategories.associate { "custom:${it.id}" to book.propertyCategoryName(it) }
    }
    var selectedCategory by rememberSaveable {
        mutableStateOf(item?.customCategoryId?.let { "custom:$it" } ?: item?.category?.name ?: Category.HOME.name)
    }
    val categoryKey = selectedCategory.takeIf(categories::containsKey) ?: Category.OTHER.name
    var fx by rememberSaveable { mutableStateOf(item?.value?.currency ?: defaultFx) }
    var value by rememberSaveable { mutableStateOf(item?.value?.amount.input()) }
    var date by rememberSaveable { mutableStateOf(item?.acquired?.toString().orEmpty()) }
    var note by rememberSaveable { mutableStateOf(item?.note.orEmpty()) }
    var debt by rememberSaveable { mutableStateOf(item?.debt?.amount.input()) }
    var debtFx by rememberSaveable { mutableStateOf(item?.debt?.currency ?: fx) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val recordId = rememberSaveable { item?.id ?: newId() }
    Panel(Modifier.fillMaxWidth()) {
        Field("Название", name, { name = it }, "Например, Квартира", limit = 100)
        Choice("Категория", categoryKey, categories.keys.toList(), categories::getValue) { selectedCategory = it }
        MoneyField("Текущая стоимость", value, { value = it }, fx, "Валюта оценки") { currency ->
            if (debt.isBlank()) debtFx = currency
            fx = currency
        }
        DayField("Дата приобретения", date, optional = true) { date = it }
        Field("Заметка", note, { note = it }, "Необязательно", limit = 1000, singleLine = false)
    }
    DebtPanel(debt, { debt = it }, debtFx) { debtFx = it }
    ErrorLine(error)
    Press("Сохранить актив", Modifier.fillMaxWidth(), IconId.CHECK, enabled = !model.working) {
        try {
            require(name.isNotBlank()) { "Введите название актива" }
            val cost = value.number("Текущая стоимость")
            val customId = categoryKey.takeIf { it.startsWith("custom:") }?.removePrefix("custom:")
            val category = if (customId == null) Category.valueOf(categoryKey) else Category.OTHER
            model.property(Property(recordId, name.trim(), category, Money(cost, fx), debt.debt(debtFx),
                date.takeIf { it.isNotBlank() }?.let(LocalDate::parse), note.trim(), customCategoryId = customId))
            error = ""
        } catch (failure: IllegalArgumentException) {
            error = failure.message ?: "Проверьте введённые суммы"
        }
    }
    if (item != null) {
        Press("Удалить актив", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить актив?", item.name, { confirm = false }) {
            confirm = false
            model.deleteProperty(item.id)
        }
    }
}

@Composable
internal fun AccountForm(ledger: AccountLedger?, defaultFx: Fx, model: DepotViewModel) {
    val item = ledger?.account
    val hasHistory = ledger?.rows?.isNotEmpty() == true
    val today = LocalDate.now()
    val recordId = rememberSaveable { item?.id ?: newId() }
    var name by rememberSaveable { mutableStateOf(item?.name.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(item?.type ?: AccountType.SAVINGS) }
    var fx by rememberSaveable { mutableStateOf(item?.balance?.currency ?: defaultFx) }
    val shownBalance by rememberSaveable { mutableStateOf(ledger?.balance?.amount?.toString()) }
    val shownCurrency by rememberSaveable { mutableStateOf(ledger?.balance?.currency) }
    val originalDevice = rememberSaveable { item?.stamp?.device.orEmpty() }
    val originalCounter = rememberSaveable { item?.stamp?.counter ?: 0L }
    val originalStamp = item?.let { Stamp(originalCounter, originalDevice) }
    var balance by rememberSaveable { mutableStateOf(ledger?.balance?.amount.input()) }
    var balanceSince by rememberSaveable { mutableStateOf(item?.balanceSince?.toString() ?: if (item == null) today.toString() else "") }
    var firstPayment by rememberSaveable { mutableStateOf(item?.loanTerms?.firstPayment?.toString().orEmpty()) }
    var dayCount by rememberSaveable { mutableStateOf(item?.loanTerms?.dayCount ?: LoanDayCount.FIXED_365) }
    var openingInterest by rememberSaveable {
        mutableStateOf(item?.loanTerms?.openingInterest?.takeIf { it.signum() != 0 }.input())
    }
    var rate by rememberSaveable { mutableStateOf(item?.annualRate.input()) }
    var maturity by rememberSaveable { mutableStateOf(item?.maturity?.toString().orEmpty()) }
    var opened by rememberSaveable { mutableStateOf(item?.opened?.toString().orEmpty()) }
    var principal by rememberSaveable { mutableStateOf(ledger?.currentAccount?.openingPrincipal.input()) }
    var manualInterest by rememberSaveable { mutableStateOf(item?.termInterestOverride?.input()) }
    var capitalization by rememberSaveable { mutableStateOf(item?.capitalization ?: Capitalization.NONE) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val balanceLabel = if (type.isDebt) "Остаток долга" else "Текущий остаток"
    val isDeposit = type == AccountType.DEPOSIT
    val hasTerm = isDeposit && opened.isNotBlank() && maturity.isNotBlank()
    val shown = shownBalance?.let { Money(it.toBigDecimal(), requireNotNull(shownCurrency)) }
    val tracking = balanceSince.takeIf(String::isNotBlank)?.let(LocalDate::parse)
    fun draftAccount(accountName: String, includeOverride: Boolean = true) = FinancialAccount(
        recordId, accountName, type, Money(
            if (balance == shown?.amount.input()) shown?.amount ?: balance.number(balanceLabel)
            else balance.number(balanceLabel), fx,
        ),
        rate.takeIf { it.isNotBlank() }?.number("Годовая ставка"),
        maturity.takeIf { it.isNotBlank() }?.let(LocalDate::parse),
        capitalization = if (isDeposit) capitalization else Capitalization.NONE,
        opened = opened.takeIf { isDeposit && it.isNotBlank() }?.let(LocalDate::parse),
        openingPrincipal = principal.takeIf { isDeposit && opened.isNotBlank() && it.isNotBlank() }?.number("Сумма при открытии"),
        termInterestOverride = manualInterest?.takeIf { includeOverride && hasTerm && it.isNotBlank() }
            ?.number("Проценты за весь срок"),
        balanceSince = tracking,
        loanTerms = if (type.isLoan && tracking != null) LoanTerms(
            dayCount, firstPayment.takeIf(String::isNotBlank)?.let(LocalDate::parse),
            openingInterest.takeIf(String::isNotBlank)?.number("Проценты на начало учёта") ?: BigDecimal.ZERO,
        ) else null,
    )
    val estimate = remember(type, balance, fx, rate, opened, principal, maturity, capitalization) {
        if (isDeposit) runCatching { draftAccount("Вклад", includeOverride = false) }.getOrNull() else null
    }
    val forecast = estimate?.depositForecast(today)
    val autoInterest = estimate?.estimatedTermInterest()?.setScale(2, RoundingMode.HALF_UP).input()

    Panel(Modifier.fillMaxWidth()) {
        if (hasHistory) KeyValue("Тип счёта", type.title)
        else Choice("Тип счёта", type, AccountType.entries, AccountType::title) { type = it }
        Field("Название счёта", name, { name = it }, "Например, Сберегательный", limit = 100)
        if (hasHistory) NumberField("$balanceLabel, ${fx.name}", balance, { balance = it })
        else MoneyField(balanceLabel, balance, { balance = it }, fx, "Валюта счёта") { fx = it }
        if (item != null && fx == shownCurrency) Copy("Изменение остатка появится в истории как корректировка.", 12, Muted)
        DayField("Дата начала учёта", balanceSince, optional = item != null && item.balanceSince == null) { balanceSince = it }
        if (type.isDebt) Copy("Если кредит уже учтён у актива, оставьте его остаток в одном месте.", 12, Muted)
    }
    if (type != AccountType.SAVINGS) Panel(Modifier.fillMaxWidth()) {
        Copy("Условия счёта", 18, bold = true)
        NumberField("Годовая ставка, %", rate, { rate = it }, if (type.isLoan) "0 для беспроцентного займа" else "Необязательно")
        if (type.isLoan) {
            Copy("Дата начала учёта задаёт день, с которого Depot рассчитывает проценты.", 12, Muted)
            if (item?.loanTerms == null && ledger?.rows?.isNotEmpty() == true) {
                Copy("Выберите дату начала учёта не позже первой записанной операции.", 12, Muted)
            }
            Choice("Дней в расчётном году", dayCount, LoanDayCount.entries, LoanDayCount::title) { dayCount = it }
            NumberField("Проценты на начало учёта, ${fx.name}", openingInterest, { openingInterest = it }, "0, если ещё не начислены")
            DayField("Первый платёж по графику", firstPayment, optional = true, allowFuture = true) { firstPayment = it }
            if (hasHistory) Copy("Изменение условий пересчитает распределение платежей в истории.", 12, Muted)
        }
        if (isDeposit) {
            Choice("Капитализация", capitalization, Capitalization.entries, Capitalization::title) { capitalization = it }
            DayField("Дата открытия", opened, optional = true) { opened = it }
            if (opened.isNotBlank()) {
                NumberField("Сумма при открытии, ${fx.name}", principal, { principal = it }, "Текущий остаток")
            }
        }
        DayField("Дата окончания", maturity, optional = true, allowFuture = true) { maturity = it }
        if (hasTerm) {
            NumberField("Проценты за весь срок, ${fx.name}", manualInterest ?: autoInterest,
                { manualInterest = it }, "Сумма по договору")
            Copy(if (manualInterest != null) "Сумма введена вручную." else
                if (autoInterest.isBlank()) "Укажите сумму и ставку для расчёта или введите проценты по договору."
                else "Расчёт от даты открытия до окончания вклада.", 12, Muted)
            if (manualInterest != null) {
                Press("Вернуть автоматический расчёт", Modifier.fillMaxWidth(), secondary = true) { manualInterest = null }
            }
        }
    }
    if (forecast != null) {
        Panel(Modifier.fillMaxWidth()) {
            Copy("Прогноз процентов", 18, bold = true)
            Copy("За ближайший месяц · ${amount(forecast.monthlyInterest, fx)}")
            if (!hasTerm) forecast.termInterest?.let { Copy("До окончания вклада · ${amount(it, fx)}") }
            if (!hasTerm && maturity.isNotBlank() && forecast.termInterest == null) {
                Copy("Сумма за весь срок слишком велика для отображения.", 12, Muted)
            }
            val basis = "От текущего остатка по фактическим дням, исходя из 365 дней в году. Без учёта налогов."
            val description = if (capitalization == Capitalization.MONTHLY) {
                "$basis Проценты прибавляются каждый месяц от сегодняшней даты."
            } else basis
            Copy(description, 12, Muted)
        }
    }
    ErrorLine(error)
    Press("Сохранить счёт", Modifier.fillMaxWidth(), IconId.CHECK, enabled = !model.working) {
        try {
            require(name.isNotBlank()) { "Введите название счёта" }
            require(item != null || tracking != null) { "Укажите дату начала учёта" }
            model.account(draftAccount(name.trim()), shown, originalStamp)
            error = ""
        } catch (failure: IllegalArgumentException) {
            error = failure.message ?: "Проверьте данные счёта"
        }
    }
    if (item != null) {
        Press("Удалить счёт", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить счёт?", "${item.name}. Счёт будет удалён вместе с историей операций.", { confirm = false }) {
            confirm = false
            model.deleteAccount(item.id)
        }
    }
}

@Composable
internal fun Lookup(defaultFx: Fx, model: DepotViewModel, select: (Listing) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf(false) }
    var crypto by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf<SearchResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    fun search() {
        val text = query.trim()
        if (busy) return
        if (text.length < 2) {
            error = "Введите тикер, название или ISIN"
            return
        }
        if (text.matches(Regex("[A-Za-z]{2}[A-Za-z0-9]{10}")) && !validIsin(text)) {
            error = "Проверьте контрольную цифру ISIN"
            return
        }
        focus.clearFocus()
        scope.launch {
            busy = true
            result = null
            error = ""
            try {
                result = model.search(text)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "Поиск недоступен. Можно ввести бумагу вручную."
            } finally {
                busy = false
            }
        }
    }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Найдите бумагу", 20, bold = true)
        Field("ISIN, тикер или название", query, { query = it; error = ""; result = null },
            "RU0009029540 или AAPL", limit = 80, onSearch = ::search)
        Press(if (busy) "Ищем бумаги…" else "Найти бумагу", Modifier.fillMaxWidth(), IconId.SEARCH, enabled = !busy, onClick = ::search)
    }
    ErrorLine(error)
    result?.let { found ->
        if (found.listings.isEmpty()) Copy("Совпадений нет", 16, bold = true)
        if (!found.globalConfigured) Copy("Для поиска по тикеру США подключите Tiingo в настройках. Поиск по зарубежному ISIN доступен с ключом Twelve Data.", 13, Muted)
        if (found.failedSources > 0) Copy("Часть источников недоступна. Проверьте сеть и настройки ключа.", 13, Rust)
        for (listing in found.listings) {
            AssetRow(listing.symbol, "${listing.name}\n${feedName(listing.feed)} · ${listing.board}", listing.currency.name,
                listing.isin.takeIf { it.isNotBlank() }, listing.category.icon()) { select(listing) }
        }
    }
    Press(if (manual) "Скрыть ручной ввод" else "Ввести бумагу вручную", Modifier.fillMaxWidth(), secondary = true) {
        manual = !manual
        crypto = false
        error = ""
    }
    Press(if (crypto) "Скрыть ввод криптовалюты" else "Добавить криптовалюту", Modifier.fillMaxWidth(),
        IconId.COIN, secondary = true) {
        crypto = !crypto
        manual = false
        error = ""
    }
    if (manual || crypto) key(crypto) {
        var symbol by rememberSaveable { mutableStateOf(if (!validIsin(query)) query.trim() else "") }
        var name by rememberSaveable { mutableStateOf("") }
        var isin by rememberSaveable { mutableStateOf(query.trim().takeIf(::validIsin).orEmpty()) }
        var fx by rememberSaveable { mutableStateOf(defaultFx) }
        var category by rememberSaveable { mutableStateOf(Category.STOCK) }
        Panel(Modifier.fillMaxWidth()) {
            Field("Тикер", symbol, { symbol = it }, hint = if (crypto) "BTC или ETH" else "", limit = if (crypto) 16 else 24)
            Field(if (crypto) "Название монеты" else "Название бумаги", name, { name = it }, limit = 100)
            if (!crypto) {
                Field("ISIN", isin, { isin = it }, "Необязательно", limit = 12)
                val categories = Category.entries.filter { it.isSecurity && it != Category.CRYPTO }
                Choice("Категория бумаги", category, categories, Category::title) { category = it }
            }
            Choice(if (crypto) "Валюта оценки" else "Валюта бумаги", fx, Fx.entries, Fx::name) { fx = it }
            Press(if (crypto) "Выбрать монету" else "Выбрать бумагу", Modifier.fillMaxWidth(), IconId.CHECK) {
                val ticker = symbol.trim().uppercase(Locale.ROOT)
                val code = if (crypto) "" else isin.trim().uppercase(Locale.ROOT)
                if (crypto && !validCryptoSymbol(ticker)) error = "Укажите тикер криптовалюты, например BTC или ETH"
                else if (ticker.isBlank()) error = "Укажите тикер"
                else if (code.isNotBlank() && !validIsin(code)) error = "Некорректный ISIN"
                else select(Listing(ticker, name.trim().ifBlank { ticker }, code, fx, category = if (crypto) Category.CRYPTO else category))
            }
        }
    }
}

@Composable
internal fun KeyForm(currentTiingo: String, currentTwelve: String, model: DepotViewModel) {
    var tiingo by remember { mutableStateOf(currentTiingo) }
    var twelve by remember { mutableStateOf(currentTwelve) }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Tiingo", 16, bold = true)
        Copy("Пакетные цены и дневная история для акций и фондов США.", 14, Muted)
        Field("Ключ Tiingo", tiingo, { tiingo = it }, password = true, limit = 256)
    }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Twelve Data", 16, bold = true)
        Copy("Поиск по ISIN, другие рынки и резерв для ранее добавленных бумаг США.", 14, Muted)
        Field("Ключ Twelve Data", twelve, { twelve = it }, password = true, limit = 256)
    }
    val changed = tiingo.trim() != currentTiingo || twelve.trim() != currentTwelve
    Press("Сохранить ключи", Modifier.fillMaxWidth(), IconId.CHECK, enabled = changed && !model.working) {
        model.marketKeys(tiingo, twelve)
    }
}

@Composable
internal fun CloudForm(config: CloudConfig?, model: DepotViewModel) {
    var folder by rememberSaveable { mutableStateOf(config?.folder.orEmpty()) }
    var user by rememberSaveable { mutableStateOf(config?.username.orEmpty()) }
    var password by remember { mutableStateOf(config?.password.orEmpty()) }
    var phrase by remember { mutableStateOf(config?.passphrase.orEmpty()) }
    var error by rememberSaveable { mutableStateOf("") }
    var disconnect by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Укажите папку WebDAV, например на сервере Nextcloud. Используйте одну папку и одну фразу шифрования на всех устройствах.", 14, Muted)
        Field("HTTPS-адрес папки", folder, { folder = it }, "https://cloud.example.org/remote.php/dav/files/user/", limit = 512,
            keyboard = KeyboardType.Uri)
        Field("Логин WebDAV", user, { user = it }, limit = 160)
        Field("Пароль приложения WebDAV", password, { password = it }, password = true, limit = 512)
        Field("Фраза шифрования", phrase, { phrase = it }, "Минимум 12 символов", password = true, limit = 256)
        Copy("Фраза нужна для расшифровки облачных данных. Сохраните её отдельно.", 12, Muted)
    }
    ErrorLine(error)
    Press("Сохранить подключение", Modifier.fillMaxWidth(), IconId.CLOUD, enabled = !model.working) {
        val settings = runCatching { CloudConfig(folder.trim(), user.trim(), password, phrase) }
        settings.onSuccess { model.cloud(it) }
            .onFailure { error = it.message.orEmpty().ifBlank { "Проверьте параметры WebDAV" } }
    }
    if (config != null) {
        Press("Отключить синхронизацию", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { disconnect = true }
        if (disconnect) Confirm("Отключить синхронизацию?", "Записи хранятся на устройстве и в облачном файле.", { disconnect = false }) {
            disconnect = false
            model.cloud(null)
        }
    }
}

@Composable
internal fun DebtPanel(value: String, onValue: (String) -> Unit, fx: Fx, onFx: (Fx) -> Unit) {
    Panel(Modifier.fillMaxWidth(), color = Surface) {
        Copy("Кредит или заём", 18, bold = true)
        Copy("Укажите остаток долга по этому активу. Он уменьшает чистый капитал.", 13, Muted)
        MoneyField("Остаток долга", value, onValue, fx, "Валюта долга", "0", onFx)
    }
}

@Composable
internal fun MoneyField(
    label: String, value: String, onValue: (String) -> Unit, fx: Fx, fxLabel: String,
    hint: String = "", onFx: (Fx) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) { NumberField(label, value, onValue, hint) }
        Column(Modifier.width(104.dp)) { Choice(fxLabel, fx, Fx.entries, Fx::name, onFx) }
    }
}

@Composable
internal fun NumberField(label: String, value: String, update: (String) -> Unit, hint: String = "", limit: Int = 32) =
    Field(label, value, update, hint, limit = limit, keyboard = KeyboardType.Decimal)

@Composable
internal fun Field(
    label: String,
    value: String,
    update: (String) -> Unit,
    hint: String = "",
    limit: Int = 100,
    keyboard: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    password: Boolean = false,
    onSearch: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(13.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(label, 12, Muted, bold = true)
        BasicTextField(
            value, { if (it.length <= limit) update(it) },
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = TextStyle(color = Ink, fontSize = 15.sp, lineHeight = 20.sp),
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            cursorBrush = SolidColor(Moss),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else keyboard,
                imeAction = if (onSearch != null) ImeAction.Search else if (singleLine) ImeAction.Next else ImeAction.Default,
            ),
            keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(shape).background(Paper)
                        .border(1.dp, Line, shape).padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && hint.isNotBlank()) Copy(hint, 13, Muted, maxLines = 1)
                    inner()
                }
            },
        )
    }
}

@Composable
internal fun <T> Choice(label: String, active: T, options: List<T>, name: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SelectField(label, name(active), IconId.DOWN) { open = true }
    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            Panel(Modifier.fillMaxWidth()) {
                Copy(label, 19, bold = true)
                Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState())) {
                    for (entry in options) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (entry == active) Tint else Surface)
                                .clickable(role = Role.Button) { select(entry); open = false }.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Copy(name(entry), 15, bold = entry == active, modifier = Modifier.weight(1f))
                            if (entry == active) Mark(IconId.CHECK, Moss, 18)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectField(label: String, value: String, icon: IconId, action: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(label, 12, Muted, bold = true)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(13.dp)).background(Paper)
                .border(1.dp, Line, RoundedCornerShape(13.dp)).clickable(role = Role.Button, onClick = action)
                .semantics { contentDescription = "$label, $value" }.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Copy(value, 14, modifier = Modifier.weight(1f))
            Mark(icon, Moss, 16)
        }
    }
}

@Composable
internal fun DayField(label: String, value: String, optional: Boolean = false, allowFuture: Boolean = false, update: (String) -> Unit) {
    val context = LocalContext.current
    val theme = when (DepotThemeMode) {
        ThemeMode.VIOLET -> R.style.Theme_Depot_VioletDialog
        ThemeMode.DARK -> android.R.style.Theme_Material_Dialog_Alert
        ThemeMode.LIGHT, ThemeMode.SYSTEM -> android.R.style.Theme_Material_Light_Dialog_Alert
    }
    val day = value.takeUnless { it.isBlank() }?.let(LocalDate::parse)
    SelectField(label, day?.label() ?: "Не указана", IconId.DATE) {
        val now = LocalDate.now()
        val selected = day ?: now
        DatePickerDialog(context, theme, { _, year, month, date ->
            update(LocalDate.of(year, month + 1, date).toString())
        }, selected.year, selected.monthValue - 1, selected.dayOfMonth).apply {
            if (!allowFuture) {
                datePicker.maxDate = now.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1
            }
            if (optional) setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "Очистить") { _, _ -> update("") }
            show()
        }
    }
}

@Composable
internal fun ErrorLine(error: String) {
    if (error.isNotBlank()) Copy(error, 13, Rust)
}

@Composable
internal fun Confirm(title: String, detail: String, dismiss: () -> Unit, acceptLabel: String = "Подтвердить", accept: () -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Panel(Modifier.fillMaxWidth()) {
            Copy(title, 20, bold = true)
            Copy(detail, 14, Muted)
            Press(acceptLabel, Modifier.fillMaxWidth(), danger = true, onClick = accept)
            Press("Отмена", Modifier.fillMaxWidth(), secondary = true, onClick = dismiss)
        }
    }
}

internal fun BigDecimal?.input() = this?.toPlainString()?.replace('.', ',').orEmpty()

internal fun String.number(label: String, fractionalDigits: Int = 8, integerDigits: Int = 16): BigDecimal {
    val value = trim().filterNot { it.isWhitespace() || it == '\u00a0' || it == '\u202f' }.replace(',', '.')
    require(value.matches(Regex("[0-9]{1,$integerDigits}([.][0-9]{1,$fractionalDigits})?"))) {
        "Проверьте поле «$label». Допустимо до $integerDigits цифр и $fractionalDigits знаков после запятой."
    }
    return value.toBigDecimal()
}

internal fun String.debt(currency: Fx): Money? =
    takeIf { it.isNotBlank() }?.number("Остаток долга")?.takeIf { it.signum() > 0 }?.let { Money(it, currency) }
