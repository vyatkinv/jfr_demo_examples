# Java Performance Profiling с JFR — Полный гайд

> Охватывает 90% реальных кейсов деградации Java-приложений.
> Все примеры воспроизводятся через `java -jar target/perf-demo.jar <scenario>`.

---

## Содержание

1. [Как устроен JFR](#1-как-устроен-jfr)
2. [Инструменты: JMC, jfr CLI, jcmd](#2-инструменты)
3. [Рабочий процесс расследования](#3-рабочий-процесс)
4. [CPU — горячие методы](#4-cpu--горячие-методы)
5. [CPU — неэффективные алгоритмы](#5-cpu--неэффективные-алгоритмы)
6. [CPU — Regex и строки](#6-cpu--regex-и-строки)
7. [Память — утечки](#7-память--утечки)
8. [Память — давление аллокаций](#8-память--давление-аллокаций)
9. [GC — humongous и паузы](#9-gc--humongous-и-паузы)
10. [Потоки — lock contention](#10-потоки--lock-contention)
11. [Потоки — дедлок](#11-потоки--дедлок)
12. [Потоки — thread starvation](#12-потоки--thread-starvation)
13. [Потоки — false sharing](#13-потоки--false-sharing)
14. [I/O — буферизация](#14-io--буферизация)
15. [JVM — исключения в hot path](#15-jvm--исключения-в-hot-path)
16. [JVM — деоптимизация](#16-jvm--деоптимизация)
17. [JVM — утечка ClassLoader](#17-jvm--утечка-classloader)
18. [Упражнения](#18-упражнения)
19. [Шпаргалка: симптом → диагноз](#19-шпаргалка)

---

## 1. Как устроен JFR

**Java Flight Recorder** (JFR) — встроенный в JVM низкоуровневый профайлер. Overhead < 2% при стандартных настройках.

### Принцип работы

```
JVM Events (CPU samples, alloc, GC, locks, I/O, ...)
          │
          ▼
   Circular Buffer (in JVM memory, configurable size)
          │
          ▼  flush/dump
    .jfr file  ──► JMC / jfr CLI / your code
```

JFR собирает **события** двух типов:
- **Duration events** — имеют начало и конец (GC, lock acquire, file read)
- **Sample events** — снапшоты по таймеру (CPU stack traces, allocation samples)

### Как запустить запись

**Вариант 1 — флаг при старте (рекомендуется)**
```bash
java -XX:StartFlightRecording=duration=60s,filename=rec.jfr,settings=profile \
     -jar target/perf-demo.jar cpu-hotspot
```

Профили настроек:
- `settings=default`  — минимальный overhead (~1%)
- `settings=profile`  — полный профиль (CPU samples, alloc, events)

**Вариант 2 — подключение к работающему процессу (jcmd)**
```bash
# Найти PID
jcmd | grep perf-demo

# Начать запись
jcmd <PID> JFR.start duration=30s filename=rec.jfr settings=profile

# Проверить статус
jcmd <PID> JFR.check

# Сохранить прямо сейчас (без ожидания duration)
jcmd <PID> JFR.dump filename=snap.jfr

# Остановить
jcmd <PID> JFR.stop
```

**Вариант 3 — программный API (в коде)**
```java
import jdk.jfr.*;

try (Recording rec = new Recording()) {
    rec.enable("jdk.CPUSample").withPeriod(Duration.ofMillis(10));
    rec.enable("jdk.ObjectAllocationInNewTLAB");
    rec.start();
    
    // ... ваш код ...
    
    rec.dump(Path.of("rec.jfr"));
}
```

**Кастомные события:**
```java
@Label("DB Query")
@Category("Application")
@StackTrace(true)
class QueryEvent extends Event {
    @Label("SQL") String sql;
    @Label("Rows") int rows;
}

// В коде:
QueryEvent ev = new QueryEvent();
ev.begin();
ev.sql = "SELECT * FROM users WHERE id = ?";
// ... выполнить запрос ...
ev.rows = resultSet.getInt("count");
ev.commit();  // записывает в JFR только если shouldCommit()
```

---

## 2. Инструменты

### JDK Mission Control (JMC)

Скачать: https://adoptium.net/jmc/ или `sdk install jmc` (SDKMAN)

```bash
# Открыть файл записи
jmc rec.jfr

# Подключиться к работающей JVM (JMX)
jmc  # File → Connect → localhost:7091
```

**Ключевые вкладки JMC:**

| Вкладка | Что показывает |
|---------|---------------|
| Automated Analysis | Автоматические предупреждения — начинать СЮДА |
| Method Profiling | Flame graph + Hot Methods (CPU) |
| Memory | Heap usage, GC events, allocation sites |
| Threads | Timeline активности потоков, lock events |
| File I/O | События FileRead/FileWrite с трассировками |
| Lock Instances | Объекты с наибольшей contention |
| GC | Паузы, типы GC, причины |
| Exceptions | Статистика исключений |

### jfr CLI (входит в JDK)

```bash
# Краткая сводка
jfr summary rec.jfr

# Распечатать события конкретного типа
jfr print --events jdk.CPUSample rec.jfr | head -100

# Только горячие методы (топ стеков)
jfr print --events jdk.ExecutionSample rec.jfr \
    | grep "method=" | sort | uniq -c | sort -rn | head -20

# Список всех типов событий в записи
jfr metadata rec.jfr
```

### Полезные jcmd команды

```bash
jcmd <PID> VM.flags                  # все JVM флаги
jcmd <PID> VM.system_properties      # свойства
jcmd <PID> Thread.print              # дамп потоков (deadlock detection!)
jcmd <PID> GC.heap_info              # текущее состояние heap
jcmd <PID> GC.run                    # принудительный System.gc()
jcmd <PID> VM.native_memory          # Native Memory Tracking
```

---

## 3. Рабочий процесс расследования

```
СИМПТОМ (медленно / OOM / таймауты)
    │
    ▼
[1] Собрать JFR запись (минимум 60 секунд под нагрузкой)
    │
    ▼
[2] Открыть JMC → Automated Analysis
    Есть предупреждения? → читать, кликать, изучать stack traces
    │
    ▼
[3] CPU % высокий?
    ├─ ДА → Method Profiling → Flame Graph
    │        Горячий метод ≠ ваш код?  → смотреть на тип объектов (аллокации, GC)
    │        Горячий метод = ваш код?  → алгоритм, regex, string concat
    └─ НЕТ → потоки BLOCKED? → Lock Instances / Monitor Events
              heap растёт?   → Memory → Allocation Profiling
              I/O events?    → File I/O / Socket I/O
    │
    ▼
[4] Isolate: воспроизвести проблему в изоляции
    Записать JFR до и после фикса → сравнить
    │
    ▼
[5] Commit fix + регрессионный тест на performance
```

**Золотые правила:**
- Всегда профилируйте под **реальной нагрузкой** (не на idle JVM)
- Минимум **60 секунд записи** для статистически значимых CPU samples
- Сравнивайте **два recording** (до/после), а не смотрите абсолютные цифры
- Не верьте микробенчмаркам без JMH — JIT делает слишком много неожиданного

---

## 4. CPU — Горячие методы

**Сценарий:** `cpu-hotspot`

**Симптом в проде:** CPU 100% на одном ядре, latency растёт, throughput падает.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=25s,filename=cpu.jfr,settings=profile \
     -jar target/perf-demo.jar cpu-hotspot
```

**Что делает сценарий:**
Метод `computeHash()` выполняет 1000 раундов XOR/rotate для каждой строки в tight loop.

**В JMC:**
1. Method Profiling → **Hot Methods**
2. Отсортировать по `Count` (количество CPU samples)
3. `CpuHotspot.computeHash()` будет занимать 95%+ всех семплов
4. Открыть Flame Graph: широкая полоса = много CPU времени
5. Кликнуть на метод → `Call Tree` → видно кто его вызывает

**Flame Graph читается так:**
```
[горизонталь = % от CPU времени]
[высота = глубина стека]
[широкая полоса = горячий метод]

run() ──── computeHash() ──── [Long.rotateLeft / xor]
           ████████████████████████████ 95% CPU
```

**Диагностические вопросы:**
- Метод — ваш код или JDK? Если JDK — смотрите кто его вызывает
- Есть ли lock/sleep в hot методе? Нет → чистый CPU
- Можно ли кешировать результат? Idempotent?

**Типичные фиксы:**
- Кеширование результата (`ConcurrentHashMap.computeIfAbsent`)
- Более эффективный алгоритм (хэширование через `MessageDigest`, hardware CRC)
- Ленивое вычисление (вычислять только при первом запросе)
- Параллелизация (если нет зависимостей между вызовами)

---

## 5. CPU — Неэффективные алгоритмы

**Сценарий:** `inefficient-sort`

**Симптом в проде:** Метод занимает секунды вместо миллисекунд; время растёт квадратично с размером данных.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=30s,filename=sort.jfr,settings=profile \
     -jar target/perf-demo.jar inefficient-sort
```

**В JMC — Method Profiling:**
- `InefficientSort.bubbleSort()` — 60-70% samples
- Внутренний swap (сравнение + перестановка) — ещё 20-30%
- Характерный паттерн: один метод + его внутренняя операция = O(n²) сигнатура

**Как отличить O(n²) от O(n log n) в профайлере:**

| Признак | O(n log n) | O(n²) |
|---------|-----------|-------|
| Hot method depth | 2-3 уровня | 4-5 уровней (inner loop visible) |
| Время при n×2 | ×2.2 | ×4 |
| CPU samples на 1 вызов внешнего метода | log(n) | n |

**Быстрая проверка сложности без кода:**
```bash
# Измерить время для n и 2n
java -jar target/perf-demo.jar inefficient-sort   # n=5000  → X ms
# Изменить N в коде на 10000, пересобрать → Y ms
# Y/X ≈ 4 → O(n²); Y/X ≈ 2.1 → O(n log n)
```

**Типичные O(n²) паттерны в проде:**
- Вложенные циклы по коллекции (`for items: for items`)
- `List.contains()` внутри цикла (лучше: `Set.contains()`)
- `String.replace()` в цикле (каждый вызов сканирует всю строку)

---

## 6. CPU — Regex и строки

### Regex: компиляция в цикле

**Сценарий:** `regex-abuse`

**Симптом:** `Pattern.compile()` занимает 30-50% CPU, хотя regex тривиальный.

**В JMC:**
- `Pattern.compile()`, `Pattern.compile0()`, `Pattern$Node.<init>()` в top methods
- Характерно: нет горячих методов из вашего бизнес-кода — весь CPU в JDK regex internals

**Фикс:**
```java
// BAD
if (Pattern.compile("[a-z]+").matcher(s).matches()) { ... }

// GOOD — компиляция один раз
private static final Pattern LETTERS = Pattern.compile("[a-z]+");
if (LETTERS.matcher(s).matches()) { ... }
```

`Pattern` — thread-safe, `Matcher` — нет. Создавать `Matcher` при каждом вызове — нормально.

### String concat в цикле

**Сценарий:** `string-concat`

**Симптом:** Аллокации растут квадратично; GC всё чаще; heap растёт.

**В JMC:**
- Allocation Profiling: `char[]` и `String` — top allocators
- Характерно: размер аллоцированных `char[]` растёт (каждая следующая строка длиннее)

**Математика:**
```
result += "item0,"          → копирует 6 байт
result += "item1,"          → копирует 12 байт
...
result += "item49999,"      → копирует 300,000 байт
Итого: 6+12+...+300,000 ≈ 7.5 GB скопировано
```

**Фикс:**
```java
// BAD
String result = "";
for (int i = 0; i < N; i++) result += "item" + i + ",";

// GOOD
StringBuilder sb = new StringBuilder(N * 8); // pre-size capacity
for (int i = 0; i < N; i++) sb.append("item").append(i).append(',');
String result = sb.toString();
```

**Другие строковые паттерны:**
```java
// String.format в hot loop — медленнее чем StringBuilder
String s = String.format("user %d: %s", id, name); // BAD in hot path

// String.split создаёт массив на каждый вызов
for (String line : bigString.split("\n")) { ... } // BAD

// Лучше: StringTokenizer или indexOf/substring
```

---

## 7. Память — Утечки

**Сценарий:** `memory-leak`

**Симптом:** Heap растёт без остановки. GC всё чаще, паузы длиннее. В итоге — OOM.

**Запуск (с маленьким heap для наглядности):**
```bash
java -Xmx256m \
     -XX:StartFlightRecording=duration=40s,filename=leak.jfr,settings=profile \
     -jar target/perf-demo.jar memory-leak
```

**В JMC:**

1. **Memory → Heap Usage** — график монотонно растёт. Никогда не опускается ниже предыдущей базовой линии.

2. **GC Events** — паузы учащаются и удлиняются. В конце видны Full GC события.

3. **Allocation Profiling** → поле `Top Allocating Methods`:
   - `MemoryLeak.run()` — `byte[]` — 100% 
   - Стек трейс укажет ТОЧНО на строку с `new byte[1024]`

4. **Live Object Summary** (если включён `-XX:+UseG1GC`):
   - Смотрим на объекты в **Old Generation** — те, что пережили несколько GC
   - `byte[]` накапливаются и не уходят

**Виды утечек:**

| Вид | Как найти в JFR |
|-----|----------------|
| Static collection | Allocation source → static method, heap монотонно растёт |
| ThreadLocal leak | Thread.currentThread()→threadLocals растут с числом потоков |
| Listener/callback | Observer pattern, объекты не unsubscribed |
| Inner class ref | Анонимный класс держит ссылку на внешний объект |
| Cache без eviction | put() без удаления |

**Диагностика после JFR:**
```bash
# Снять heap dump
jcmd <PID> GC.heap_dump heap.hprof

# Открыть в Eclipse MAT или VisualVM
# Найти: Objects with largest Retained Heap → trace to GC root
```

---

## 8. Память — Давление аллокаций

**Сценарий:** `allocation-storm` и `gc-pressure`

**Симптом:** Нет утечки (heap не растёт), но GC работает постоянно, CPU GC threads = 20-40%.

**Запуск:**
```bash
java -Xmx512m -verbose:gc \
     -XX:StartFlightRecording=duration=25s,filename=alloc.jfr,settings=profile \
     -jar target/perf-demo.jar allocation-storm
```

**В JMC:**

1. **GC Events** → считаем количество Young GC за 10 секунд
   - Норма: < 5/сек
   - Проблема: > 20/сек, каждая по 1-5мс = 100+ мс/сек на GC

2. **Memory → Allocation Rate** (MB/sec)
   - Норма для большинства приложений: < 100 MB/s
   - Тревога: > 500 MB/s

3. **Allocation Profiling** → смотрим топ аллокаторов:
   ```
   Type          | Count    | Total bytes | Top method
   DataPoint     | 5,000,000| 240 MB      | AllocationStorm.run()
   String        | 5,000,000| 160 MB      | AllocationStorm.run()
   ```

**Типы TLAB событий в JFR:**

| Событие | Значение |
|---------|---------|
| `jdk.ObjectAllocationInNewTLAB` | Обычная аллокация в буфере |
| `jdk.ObjectAllocationOutsideTLAB` | Большой объект, вне буфера — дороже |
| `jdk.ObjectAllocationSample` | Sampling (Java 16+, меньше overhead) |

**Фиксы:**
```java
// Паттерн 1: Object pool
class DataPointPool {
    private final ArrayDeque<DataPoint> pool = new ArrayDeque<>();
    DataPoint borrow() { return pool.isEmpty() ? new DataPoint() : pool.pop(); }
    void release(DataPoint p) { p.reset(); pool.push(p); }
}

// Паттерн 2: Reuse arrays instead of creating new lists
DataPoint[] batch = new DataPoint[1000]; // allocate once
while (running) {
    int count = fillBatch(batch); // fill in-place
    process(batch, count);
    // batch itself is reused
}

// Паттерн 3: Primitive arrays вместо boxed types
int[] values = new int[1000];      // GOOD: 4KB contiguous
Integer[] boxed = new Integer[1000]; // BAD: 1000 heap objects + array
```

---

## 9. GC — Humongous и паузы

**Сценарий:** `humongous-alloc`

**Симптом:** G1GC делает неожиданные Full GC, несмотря на достаточный heap.

**Запуск:**
```bash
java -Xmx256m -XX:+UseG1GC -XX:G1HeapRegionSize=1m \
     -Xlog:gc*:gc.log:time,uptime \
     -XX:StartFlightRecording=duration=25s,filename=humongous.jfr \
     -jar target/perf-demo.jar humongous-alloc
```

**G1GC регионы:**
```
Heap = N регионов по (1-32) MB каждый
Humongous object = объект > 50% размера региона

1MB регион → объект > 512KB → Humongous
4MB регион → объект > 2MB → Humongous

Humongous объекты:
  - Занимают ЦЕЛЫЕ регионы (даже если объект 501KB, занимает 1MB регион)
  - Не перемещаются во время обычного GC
  - Освобождаются только в Concurrent Mark или Full GC
```

**В JMC:**
- GC Events → фильтр по `G1HeapRegion` или `Humongous`
- Old Gen растёт, хотя объекты должны быть short-lived
- Full GC / Mixed GC чаще обычного

**Как найти источник:**
```bash
# В JFR: jdk.G1HeapRegionInformation events
# Или: включить диагностику
java -Xmx256m -XX:+UseG1GC \
     -XX:+UnlockDiagnosticVMOptions \
     -XX:+G1PrintHeapRegions \
     -jar target/perf-demo.jar humongous-alloc 2>&1 | grep -i humongous
```

**Фиксы:**
1. Увеличить `G1HeapRegionSize` (1-32 MB, степень двойки) → меньше объектов становятся Humongous
2. Заменить большой массив на стриминговую обработку (NIO, Scanner)
3. Использовать `ByteBuffer.allocateDirect()` (off-heap, не влияет на GC)

---

## 10. Потоки — Lock Contention

**Сценарий:** `lock-contention`

**Симптом:** CPU низкий, throughput тоже низкий, потоки почти всегда BLOCKED.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=20s,filename=locks.jfr,settings=profile \
     -jar target/perf-demo.jar lock-contention
```

**В JMC:**

1. **Threads → Thread Activity** (Timeline)
   - Посмотрите на цвета: ORANGE = BLOCKED (ждёт монитор)
   - Если большинство потоков оранжевые — contention

2. **Lock Instances** (или Monitor Events)
   - Отсортировать по `Count` — сколько раз потоки ждали этот объект
   - Колонка `Duration` — суммарное время ожидания
   - Кликнуть на объект → Stack Traces → кто держит лок

3. **jdk.JavaMonitorEnter** события:
   ```
   Object: Counter@0x7f2b4c0d8a80
   Duration: 125 ms
   Stack: LockContention.lambda$run$0() line 45
   ```

**Диагностика серьёзности:**
```
Contention ratio = (время ожидания лока) / (общее время потока)

< 5%   — нормально
5-20%  — обратить внимание
> 20%  — проблема
> 50%  — критично
```

**Иерархия синхронизации (от быстрого к медленному):**
```java
// 1. Лучше всего: избегать shared state
// 2. Атомики (CAS, без блокировки)
AtomicLong counter = new AtomicLong();
counter.incrementAndGet();          // ~5 нс

// 3. LongAdder — под contention лучше AtomicLong
LongAdder adder = new LongAdder();
adder.increment();                  // ~2 нс (striped counters)
adder.sum();                        // суммирует все stripes

// 4. Concurrent collections
ConcurrentHashMap<K,V> map = ...;   // segmented locking
map.put(k, v);                      // лок только одного сегмента

// 5. ReentrantLock (больше контроля чем synchronized)
ReentrantLock lock = new ReentrantLock(true); // fair
lock.tryLock(100, TimeUnit.MILLISECONDS);      // таймаут

// 6. synchronized — самый медленный при contention
synchronized(this) { ... }
```

---

## 11. Потоки — Дедлок

**Сценарий:** `deadlock`

**Симптом:** Приложение зависает (hang). CPU = 0. Потоки не двигаются.

**Обнаружение без JFR:**
```bash
# Мгновенный дамп потоков — JVM сам находит дедлоки
jcmd <PID> Thread.print

# Вывод будет содержать:
# Found one Java-level deadlock:
# =============================
# "Deadlock-T1":
#   waiting to lock monitor 0x00007f2b4c0d8a80 (object 0x..., a java.lang.Object),
#   which is held by "Deadlock-T2"
# "Deadlock-T2":
#   waiting to lock monitor 0x00007f2b4c0d8b00 (object 0x..., a java.lang.Object),
#   which is held by "Deadlock-T1"
```

**В JMC:**
1. **Thread Activity** — два потока заморожены (нет переходов состояний)
2. **jdk.JavaMonitorEnter** — события с огромной/бесконечной длительностью
3. JMC Automated Analysis может явно показать `Deadlock` warning

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=15s,filename=deadlock.jfr \
     -jar target/perf-demo.jar deadlock
```

**Предотвращение:**

```java
// ПРАВИЛО: всегда захватывать локи в одном и том же порядке
// Определить порядок по System.identityHashCode() или по ID объектов

void transfer(Account from, Account to, long amount) {
    Account first  = from.id() < to.id() ? from : to;   // меньший ID — первый
    Account second = from.id() < to.id() ? to   : from;
    synchronized (first) {
        synchronized (second) {
            from.debit(amount);
            to.credit(amount);
        }
    }
}
```

**Другие инструменты:**
```java
// ReentrantLock.tryLock() с таймаутом — позволяет отступить
if (lockA.tryLock(100, TimeUnit.MS)) {
    if (lockB.tryLock(100, TimeUnit.MS)) {
        try { doWork(); } finally { lockB.unlock(); }
    } else {
        lockA.unlock(); // отступить, попробовать снова
    }
}
```

---

## 12. Потоки — Thread Starvation

**Сценарий:** `thread-starvation`

**Симптом:** P99 latency в 100x выше P50. CPU низкий. Задачи ждут в очереди.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=60s,filename=pool.jfr,settings=profile \
     -jar target/perf-demo.jar thread-starvation
```

**В JMC:**
1. **Thread Activity** — только 2 потока RUNNABLE, остальные нет вовсе (они даже не созданы — в очереди пула)
2. **jdk.ThreadSleep** — 2 активных потока постоянно в sleep (имитация I/O)
3. Посчитайте: 500 задач × 100мс / 2 потока = 25 секунд ожидания у последних задач

**Правила для размера thread pool:**

```
CPU-bound задачи:   pool size = CPU cores + 1
I/O-bound задачи:   pool size = CPU cores × (1 + I/O wait time / CPU time)

Пример: 8 ядер, задача 100мс I/O + 10мс CPU
  pool size = 8 × (1 + 100/10) = 88 потоков

Или: используйте virtual threads (Java 21)
```

**Virtual Threads (Java 21+):**
```java
// Создать миллион виртуальных потоков — не проблема
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 500; i++) {
        executor.submit(() -> {
            Thread.sleep(100); // блокируется виртуальный поток, не платформенный
            return compute();
        });
    }
}
// Virtual threads монтируются/демонтируются с carrier threads автоматически
```

**JFR для Virtual Threads (Java 21+):**
- `jdk.VirtualThreadMount` / `jdk.VirtualThreadUnmount` — когда VT привязывается/отвязывается от платформенного потока
- `jdk.VirtualThreadPinned` — VT заблокирован и не может демонтироваться (проблема!)
  - Причины: `synchronized` блок, native метод

---

## 13. Потоки — False Sharing

**Сценарий:** `false-sharing`

**Симптом:** Два потока работают с разными данными, но производительность хуже чем при однопоточном выполнении.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=30s,filename=false-sharing.jfr,settings=profile \
     -jar target/perf-demo.jar false-sharing
```

**В JMC:**
- Method Profiling: обе функции `incrementA` и `incrementB` горячие
- Это неожиданно — каждый поток пишет только в свой volatile long

**Объяснение:**
```
Кэш-линия = 64 байта = 8 × long

BadCounters {
  volatile long a;  ← адрес X
  volatile long b;  ← адрес X+8
}
Оба в ОДНОЙ кэш-линии!

Когда T1 пишет a → инвалидирует кэш-линию у T2
Когда T2 пишет b → инвалидирует кэш-линию у T1
Каждая запись → cache miss → ~100 нс задержка вместо ~1 нс
```

**Фикс:**
```java
// Вариант 1: Padding вручную
class PaddedCounter {
    volatile long value;
    long p1, p2, p3, p4, p5, p6, p7; // 56 байт padding
}

// Вариант 2: @Contended (требует --add-opens или JVM флаг)
// Добавить в JVM аргументы: -XX:-RestrictContended
@jdk.internal.vm.annotation.Contended
class ContendedCounter {
    volatile long value;
}

// Вариант 3: LongAdder (уже решает false sharing внутри)
LongAdder adder = new LongAdder(); // striped counters с padding
```

**Как диагностировать через perf (Linux):**
```bash
perf stat -e cache-misses,cache-references,LLC-store-misses \
     java -jar target/perf-demo.jar false-sharing

# false sharing проявляется как:
# cache-misses > 10% от cache-references
# LLC-store-misses высокий при простых операциях
```

---

## 14. I/O — Буферизация

**Сценарий:** `unbuffered-io`

**Симптом:** Чтение/запись файлов занимает в 10-1000x больше времени чем должно.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=20s,filename=io.jfr,settings=profile \
     -jar target/perf-demo.jar unbuffered-io
```

**В JMC → File I/O:**
```
BAD (unbuffered):
  Event: jdk.FileRead
  Duration: 0.001 ms
  Bytes: 1
  Count: 1,048,576
  Total duration: ~2000 ms
  Stack: UnbufferedIo.readUnbuffered()

GOOD (buffered):
  Event: jdk.FileRead
  Duration: 0.05 ms
  Bytes: 8192
  Count: 128
  Total duration: ~7 ms
  Stack: UnbufferedIo.readBuffered()
```

**Паттерн: Buffering на каждом уровне**
```java
// File I/O
new BufferedInputStream(new FileInputStream(path), 64 * 1024)
new BufferedReader(new FileReader(path), 64 * 1024)
Files.readAllBytes(path)  // один read() системный вызов

// Network I/O  
new BufferedInputStream(socket.getInputStream(), 64 * 1024)

// NIO — самое эффективное
FileChannel channel = FileChannel.open(path);
ByteBuffer buf = ByteBuffer.allocateDirect(64 * 1024);
while (channel.read(buf) > 0) {
    buf.flip();
    process(buf);
    buf.clear();
}

// Читать весь файл — когда файл помещается в память
String content = Files.readString(path);          // Java 11+
byte[] bytes = Files.readAllBytes(path);
List<String> lines = Files.readAllLines(path);
```

**Запись тоже нуждается в буферизации:**
```java
// BAD: каждый println → write() syscall
PrintWriter pw = new PrintWriter(new FileWriter(path));

// GOOD: буфер сбрасывается каждые 8KB
PrintWriter pw = new PrintWriter(new BufferedWriter(new FileWriter(path), 65536));

// NIO: самый быстрый вариант
try (FileChannel fc = FileChannel.open(path, WRITE, CREATE, TRUNCATE_EXISTING)) {
    ByteBuffer buf = ByteBuffer.wrap(data);
    fc.write(buf);
}
```

---

## 15. JVM — Исключения в hot path

**Сценарий:** `exception-flow`

**Симптом:** Простая операция (парсинг, валидация) медленнее ожидаемого в 10-50x.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=15s,filename=exc.jfr \
     -XX:+UnlockDiagnosticVMOptions \
     -jar target/perf-demo.jar exception-flow
```

**В JMC → Exceptions:**
- `jdk.ExceptionStatistics` — суммарные счётчики по типу
- `jdk.ExceptionThrow` — каждое событие с типом и стеком

```
Exception Type         | Count   | Rate/sec
NumberFormatException  | 500,000 | 200,000/s
```

**Почему исключения медленные:**
```
new Exception() / throw:
1. Выделить объект в heap: ~50 нс
2. fillInStackTrace(): обойти весь call stack: ~500-2000 нс (зависит от глубины)
3. JIT не может инлайнить через try/catch пути
4. Deoptimization: JIT сначала компилирует оптимистично,
   при первом exception — деоптимизирует и перекомпилирует
```

**Исключения без stacktrace (экстренный вариант):**
```java
// Создать один раз — никогда не бросать с fillInStackTrace
private static final NumberFormatException INVALID =
    new NumberFormatException("invalid") {
        @Override public synchronized Throwable fillInStackTrace() { return this; }
    };

// Или флаг JVM (JVM иногда делает это сам для частых исключений):
// -XX:-OmitStackTraceInFastThrow  ← отключить автооптимизацию (для отладки)
```

**Типичные паттерны замены:**
```java
// BAD: exception для проверки числа
try { return Integer.parseInt(s); }
catch (NumberFormatException e) { return defaultVal; }

// GOOD: проверить сначала
private static boolean isNumeric(String s) {
    if (s == null || s.isEmpty()) return false;
    for (char c : s.toCharArray()) if (c < '0' || c > '9') return false;
    return true;
}

// BAD: exception для отсутствующего ключа
try { return map.get(key).toString(); }
catch (NullPointerException e) { return ""; }

// GOOD:
return Optional.ofNullable(map.get(key)).map(Object::toString).orElse("");
```

---

## 16. JVM — Деоптимизация

**Сценарий:** `deoptimization`

**Симптом:** После работы приложения некоторое время оно вдруг замедляется; CPU samples показывают методы, которые раньше были быстрыми.

**Запуск:**
```bash
java -XX:StartFlightRecording=duration=30s,filename=deopt.jfr,settings=profile \
     -XX:+PrintCompilation \
     -jar target/perf-demo.jar deoptimization 2>&1 | grep -E "made not entrant|deoptimizing"
```

**В JMC → Compiler:**
- `jdk.Deoptimization` события: метод, причина (`class_check`, `bimorphic`, `null_check`), действие (`reinterpret`, `make_not_entrant`)
- `jdk.Compilation` — после деоптимизации JIT перекомпилирует метод

**Причины деоптимизации:**

| Причина | Что произошло | Фикс |
|---------|--------------|------|
| `class_check` | JIT предположил один тип, встретил другой | Монофморфный callsite |
| `bimorphic` → megamorphic | >2 типов в callsite | Sealed interface / final class |
| `null_check` | JIT убрал null-check, получил NPE | Убрать nulls, использовать Optional |
| `unstable_if` | Ветка, которая "никогда не выполнялась", выполнилась | Прогрев с реальными данными |
| `speculate_class` | CHA (Class Hierarchy Analysis) инвалидирована загрузкой нового класса | Закрыть иерархию (final, sealed) |

**Мегаморфный callsite:**
```java
// JIT инлайнит виртуальный вызов только для 1-2 типов (mono/bimorphic)
// При 3+ типах (megamorphic) — indirect call без инлайнинга

interface Shape { double area(); }
class Circle implements Shape { ... }
class Square implements Shape { ... }
class Triangle implements Shape { ... }  // добавление 3-го типа → megamorphic

// Если shapes[] содержит все 3 типа — callsite мегаморфный
double total = 0;
for (Shape s : shapes) total += s.area(); // виртуальный вызов не инлайнится
```

**-XX:+PrintCompilation расшифровка:**
```
   117   15  s  3   java.lang.String::hashCode (55 bytes)
   │     │   │  │   └── размер метода в байтах
   │     │   │  └── уровень компиляции (0=интерпретатор, 1-3=C1, 4=C2/Graal)
   │     │   └── синхронизированный метод
   │     └── compile ID
   └── timestamp

Деоптимизация:
   142   15  s  3   java.lang.String::hashCode (55 bytes)   made not entrant
```

---

## 17. JVM — Утечка ClassLoader

**Сценарий:** `classloader-leak`

**Симптом:** `java.lang.OutOfMemoryError: Metaspace`. Heap стабилен, Metaspace растёт.

**Запуск:**
```bash
java -XX:MaxMetaspaceSize=128m \
     -XX:StartFlightRecording=duration=60s,filename=cl.jfr \
     -jar target/perf-demo.jar classloader-leak
```

**В JMC:**
1. **Memory → Metaspace** — растёт монотонно (если показывает)
2. **Class Loading** → `jdk.ClassLoad` — одни и те же классы загружаются снова и снова
3. `jdk.ClassLoaderStatistics` — количество ClassLoader'ов растёт

**Проверка через jcmd:**
```bash
jcmd <PID> VM.classloaders         # список всех ClassLoader'ов
jcmd <PID> VM.class_hierarchy      # иерархия загруженных классов
```

**Почему ClassLoader нельзя собрать:**
```
ClassLoader → Classes → Class objects → static fields → объекты
              ▲
GC Root ──────┘ (если есть сильная ссылка на ClassLoader)

Цепочка удержания:
ThreadLocal → ClassLoader → все классы → (8 KB статики × N загрузок)
```

**Типичные случаи в продакшне:**
- Hot reload в Tomcat/JBoss — webapp ClassLoader не освобождается
- JDBC driver загружается в new ClassLoader каждый раз
- Scripting engine (Groovy, JS) создаёт ClassLoader на каждый скрипт
- OSGi bundleContext не деактивирован

**Фикс:**
```java
// BAD
URLClassLoader cl = new URLClassLoader(urls);
cl.loadClass("...");
// cl не закрыт → MetaSpace утечка

// GOOD
try (URLClassLoader cl = new URLClassLoader(urls)) {
    cl.loadClass("...");
} // cl.close() вызывается автоматически

// ВАЖНО: close() освобождает native ресурсы, но
// GC объекта ClassLoader произойдёт только когда
// нет сильных ссылок на него или его классы!
```

---

## 18. Упражнения

Для каждого упражнения: запустить сценарий → открыть JFR в JMC → найти проблему → верифицировать вывод из `jfrHint()`.

### Упражнение 1: CPU Hotspot Investigation
```bash
java -Xss512k \
     -XX:StartFlightRecording=duration=25s,filename=ex1.jfr,settings=profile \
     -jar target/perf-demo.jar cpu-hotspot
```
**Задача:** Найти метод, потребляющий >80% CPU. Определить:
- Полное имя метода (класс + метод)
- % CPU
- Что именно делает метод (по Flame Graph)
- Предложить фикс

### Упражнение 2: Бинарный поиск утечки
```bash
java -Xmx128m \
     -XX:StartFlightRecording=duration=35s,filename=ex2.jfr,settings=profile \
     -jar target/perf-demo.jar memory-leak
```
**Задача:**
1. Подтвердить утечку через график Heap Usage
2. Найти тип утекающего объекта (Allocation Profiling)
3. Найти строку кода, создающую объект (Stack Trace)
4. Объяснить почему GC не может его собрать

### Упражнение 3: Найти bottleneck в многопоточном коде
```bash
java -XX:StartFlightRecording=duration=20s,filename=ex3.jfr,settings=profile \
     -jar target/perf-demo.jar lock-contention
```
**Задача:**
1. Посмотреть Thread Activity — сколько потоков BLOCKED?
2. Найти объект с наибольшей contention (Lock Instances)
3. Найти строку кода где блокировка
4. Написать исправленную версию с AtomicLong

### Упражнение 4: Диагностика дедлока
```bash
java -XX:StartFlightRecording=duration=15s,filename=ex4.jfr \
     -jar target/perf-demo.jar deadlock &
PID=$!
sleep 3
jcmd $PID Thread.print
```
**Задача:**
1. Найти дедлок через `Thread.print`
2. Определить оба потока и оба лока
3. Найти в коде строки, где каждый поток захватывает лок
4. Предложить фикс с consistent lock ordering

### Упражнение 5: GC Pressure профилирование
```bash
java -Xmx256m -verbose:gc \
     -XX:StartFlightRecording=duration=25s,filename=ex5.jfr,settings=profile \
     -jar target/perf-demo.jar allocation-storm
```
**Задача:**
1. Подсчитать количество Young GC за 10 секунд
2. Найти allocation rate (MB/s)
3. Найти топ-3 аллокатора по Total Bytes
4. Предложить оптимизацию для каждого

### Упражнение 6: I/O Performance Audit
```bash
java -XX:StartFlightRecording=duration=20s,filename=ex6.jfr,settings=profile \
     -jar target/perf-demo.jar unbuffered-io
```
**Задача:**
1. Сравнить количество FileRead событий в unbuffered и buffered части
2. Сравнить среднюю длительность одного FileRead события
3. Вычислить overhead (в %) от unbuffered I/O
4. Какой размер буфера оптимален для вашего случая?

### Упражнение 7: Full Investigation (финальный экзамен)
```bash
# Запустить два сценария последовательно
java -Xmx512m \
     -XX:StartFlightRecording=duration=50s,filename=ex7.jfr,settings=profile \
     -jar target/perf-demo.jar gc-pressure
```
**Задача:** Без подсказок определить:
1. Что является основным bottleneck?
2. Где в коде проблема?
3. Какой фикс применить?

---

## 19. Шпаргалка

### Симптом → Диагноз → Инструмент JFR

| Симптом | Вероятная причина | JFR/JMC путь |
|---------|------------------|--------------|
| CPU 100%, latency высокий | Hot method | Method Profiling → Hot Methods |
| CPU низкий, throughput низкий | Lock contention | Threads → Lock Instances |
| CPU низкий, heap растёт | Memory leak | Memory → Heap Usage + Allocation Profiling |
| GC работает постоянно | Allocation pressure | GC Events + Allocation Rate |
| Случайные Full GC | Humongous allocation | GC Events → filter G1HeapRegion |
| P99 >> P50 latency | Thread pool too small | Thread Activity (только N threads running) |
| Metaspace OOM | ClassLoader leak | Class Loading → ClassLoad events |
| Приложение зависло | Deadlock или infinite loop | Thread.print (jcmd) + Thread Activity |
| Медленный старт | JIT warmup / class loading | Compilation events + ClassLoad |
| Деградация со временем | Deoptimization или leak | Deoptimization events + Heap trend |

### Быстрые команды

```bash
# Полная запись 60 секунд
java -XX:StartFlightRecording=duration=60s,filename=rec.jfr,settings=profile -jar app.jar

# Подключиться к живому процессу
jcmd $(pgrep -f app.jar) JFR.start duration=60s filename=rec.jfr settings=profile

# Краткая сводка записи
jfr summary rec.jfr

# Топ методов по CPU
jfr print --events jdk.ExecutionSample rec.jfr | grep "method=" | sort | uniq -c | sort -rn | head

# Все GC события
jfr print --events jdk.GarbageCollection rec.jfr

# Топ аллокаций
jfr print --events jdk.ObjectAllocationInNewTLAB rec.jfr | grep "objectClass=" | sort | uniq -c | sort -rn | head

# Все исключения
jfr print --events jdk.ExceptionStatistics rec.jfr

# Thread dump (не JFR)
jcmd <PID> Thread.print | grep -E "^\"" | sort
```

### Флаги JVM для диагностики

```bash
# GC логирование (всегда включать в prod)
-Xlog:gc*:gc.log:time,uptime,pid

# GC tuning
-XX:+UseG1GC -Xms512m -Xmx512m -XX:MaxGCPauseMillis=200

# Для ClassLoader отладки
-verbose:class

# Для компиляции
-XX:+PrintCompilation -XX:+PrintInlining

# Native Memory Tracking
-XX:NativeMemoryTracking=detail
# затем: jcmd <PID> VM.native_memory
```

---

*Построено для JDK 17+. Все сценарии проверены на OpenJDK 21 с G1GC.*
