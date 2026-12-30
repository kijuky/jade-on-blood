# jade-on-blood

[Blood](https://github.com/anomalyco/blood) で書いた、[JADE](https://github.com/kijuky/jade) のコンテナーです。分割コンテナー（split container）の FrontEnd としても、通常のコンテナーとしても参加できます。
端末側を JVM なしのネイティブの実行ファイルにし、本物の JADE 4.6.0 のメインコンテナーにつなぎます。メインコンテナーになり、本物の JADE のコンテナーを受け入れることもできます。
Linux の x86_64 では、平文でつなぐ見本の実行ファイルは約 1.1MB で、libc のほかに要るものはありません。

試作の段階です。

## 使い方

依存に加えます。Blood の版は [`workspace.blood`](workspace.blood) の `toolchain` に合わせてください。

```blood
Package {
    name: "app"
    entry: "app.main"
    toolchain: "0.0.26"
    deps: [
        Dep { name: "jade", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade" }, caps: [.Net, .Clock, .Scheduler] }
        Dep { name: "jade.acl", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/acl" }, caps: [] }
        Dep { name: "jade.java", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/java" }, caps: [] }
        Dep { name: "jade.replica", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/replica" }, caps: [.Net, .Clock, .Scheduler, .Random] }
        Dep { name: "jade.wasm", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wasm" }, caps: [.Net, .Clock, .Scheduler, .Random] }
        Dep { name: "jade.wasm.agent", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wasm/agent" }, caps: [], allow_ffi: true }
        Dep { name: "jade.wasm.engine", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wasm/engine" }, caps: [] }
        Dep { name: "jade.wasm.wasmtime", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wasm/wasmtime" }, caps: [], allow_ffi: true }
        Dep { name: "jade.wire", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wire" }, caps: [.Net] }
    ]
    grants: [Grant { via: ["jade", "jade.internal"], caps: [.Net, .Clock, .Scheduler] }]
}
```

`jade.java`、`jade.replica`、`jade.wasm` とその下は、使うときだけで構いません。

接続は `run` が受け持ちます。自分の `scope` の中で `fork` し、エージェントが終わったら `stop` で終わらせます。

```blood
/// 5 秒のうちに届いた最初の依頼に、返事をする。
fn answer_once(c: jade.Container) needs { std.sys.Clock } fails { jade.Disconnected, jade.NoMessage, jade.Refused, jade.acl.Bad } {
    let me = c.register("blood")?
    defer c.deregister(move me)
    let m = me.receive_where(5000, { m => m.performative is .Request })?
    c.send(me, m.reply(.Inform))?
}

fn join(addr: std.sys.SocketAddr) needs { jade.wire.Wire, std.sys.Clock, std.tasks.Tasks, std.Log } fails { jade.Ended } {
    let c = jade.Container.new(jade.Config { addr })
    defer jade.Container.close(move c)
    scope {
        let link = fork { c.run()? }
        let answered: Option<()> = try answer_once(c)
        c.stop()
        std.tasks.Task.join(move link)?
        if answered is .None { std.Log.warn("no request was answered") }
    }
}
```

DF に登録されたサービスの知らせは、`jade.df.subscribe` で受け取ります。取り消しを忘れると、検査で止まります。

```blood
/// 本屋が現れるか、いなくなるのを、1 分だけ待つ。
fn await_change(c: jade.Container, mut me: jade.Agent) needs { std.sys.Clock, std.Log } fails { jade.Disconnected, jade.NoMessage, jade.Refused, jade.acl.Bad } {
    let news = jade.df.subscribe(c, me, jade.df.Description { services: [jade.df.Service { kind: "book-selling" }] })?
    defer jade.df.Subscription.cancel(move news, c, me)
    for d in news.next(mut me, 60_000)? {
        let who = if d.agent is .Some(a) { a.name } else { "?" }
        if d.services.len() == 0 { std.Log.info("$who has gone") } else { std.Log.info("$who sells books") }
    }
}
```

ほかのメッセージも受け取るエージェントは、`receive` したものを `news.read` に渡して、知らせかどうかを見分けます。

AMS から頼まれてエージェントを作るには、作れる種類を `Config.classes` に書き、頼まれたものを `next_birth` で受け取って動かします。
種類の名前は、JADE の `ObjectManager` と同じ書き方です。頼む側が付けた条件が、1 つでも合わなければ断ります。

```blood
let config = jade.Config { addr, classes: ["example.Echo[version=1.2]"] }
```

| 頼まれた名前 | 結果 |
|---|---|
| `example.Echo`、`example.Echo[version=1.2]`、`example.Echo[runtime=blood]` | 作る。`runtime` は、書かなければ `blood` とみなす |
| `example.Echo[version=2]`、`example.Echo[runtime=wasm]`、`example.Echo[color=red]` | 断る。合わなかった条件を返す |

見本の [`examples/echo`](examples/echo) は、受け取ったメッセージの頭に `echo:` を付けて返すエージェントです。
平文でつなぐ [`echo_tcp`](examples/echo_tcp) と、TLS でつなぐ [`echo_tls`](examples/echo_tls) が、同じエージェントを使います。

```shell
blood build echo_tcp.main -o build/echo_tcp
build/echo_tcp 127.0.0.1 1099 blood
```

## 通常のコンテナーとして参加する

`Container.new` の代わりに `Container.full` で作ると、BackEnd を挟まず、通常のコンテナーとして参加します。エージェントの書き方は変わりません。

```blood
let c = jade.Container.full(jade.Config { addr }, jade.Door { listen, host: "agents.example.com", name: "blood" })
```

| | `Container.new`（分割コンテナー） | `Container.full`（通常のコンテナー） |
|---|---|---|
| 接続の向き | こちらからつなぐだけ | メインコンテナーとほかのコンテナーが、`listen` にもつなぎに来る |
| メッセージの通り道 | いつもメインコンテナーの BackEnd を通る | 宛先のコンテナーへ直接届ける |
| 接続が切れている間 | BackEnd がためておき、つなぎ直すと届く | 送る側が待ち、届かなければ失敗になる |
| 送ったものが届かないとき | AMS から `FAILURE` が届く | 同じ |
| メインコンテナーが起動し直したとき | BackEnd を作り直し、登録し直す | 参加し直し、登録し直す |
| メインコンテナーの予備への引き継ぎ | `others` につなぎ直す | 予備からの知らせで、続きのまま移る |
| 一時休止、TLS、`jade.replica` | 使える | 使えない |

- つないできた相手を確かめる仕組みは、JADE と同じく、ありません。`listen` に届くだれもがエージェントを作ったり消したりできるので、信用できるネットワークだけで待ち受けてください
- 送信は、宛先のコンテナーに届くまで戻りません。同時に進めるのは 8 つまでです
- エージェントの移動（JADE の `AgentMobilityService`）には対応していません。Java のクラスを運ぶ仕組みのためです

## メインコンテナーになる

`Container.main` で作ると、JVM なしでプラットフォームを受け持ちます。本物の JADE の通常のコンテナーと、`Container.full` のコンテナーが参加できます。自分のエージェントの書き方は変わりません。

```blood
let c = jade.Container.main(jade.Platform { listen, name: "home" })
```

```shell
java -cp ... jade.Boot -container -host 127.0.0.1 -port 1099 -agents "alice:example.Alice"
```

- どのコンテナーにだれがいるかを受け持ち、メッセージは宛先のコンテナーへ直接届きます。名前の重なる登録は断ります
- コンテナーが落ちると、約 1 秒で名簿から外し、そこにいたエージェントの名前を空けます
- 起動し直すと名簿は空になります。`Container.full` のコンテナーは、自分で参加し直します。本物の JADE のコンテナーは参加し直さないので、起動し直してください
- トピックは、JADE の側でも `TopicManagementService` を動かすと、コンテナーをまたいで届きます
- 分割コンテナー（`Container.new` など）は受け入れません
- つないできた相手は確かめません。JADE と同じく、AMS も、プラットフォームの中のだれの頼みでも聞きます。信用できるネットワークだけで待ち受けてください

| 頼む先 | 頼めること |
|---|---|
| AMS | 名簿の検索と、よそのエージェントの登録、変更、取り消し。エージェントの作成、終了、一時停止、再開。コンテナーの一覧、そこにいるエージェント、居場所。コンテナーとプラットフォームの終了。プラットフォームの説明 |
| AMS（JADE のコンテナーどうし） | 状態を持ったままの移動と複製。Java のクラスを運ぶので、Blood のコンテナーとの間ではできません |
| DF | 登録、変更、取り消し、検索、購読。期限（`lease-time`）も守ります |

どちらも `jade.df` や、JADE の `DFService` と `AMSService` からそのまま使えます。次のものには答えません。

- 監視の道具（RMA、Sniffer、Introspector）の購読と操作、動かしたあとの MTP の追加と取り外し
- DF どうしの連合と、少しずつ受け取る検索（`DFService` の反復検索）

登録と購読はメモリにだけあり、起動し直すと消えます。Blood の `jade.df.subscribe` は、自分で頼み直します。

1 台の中で 250 個の `Container.full` を参加させたところ、メインコンテナーは約 30 スレッドと 5MB で動きました。

### 予備のメインコンテナー

`others` にほかのメインコンテナーの住所を書くと、動いているものがあればその予備になり、いなくなったら代わります。なければ自分が務めます。両方に互いの住所を書いておけば、どちらを先に起動してもかまいません。

```blood
let c = jade.Container.main(jade.Platform { listen, others: [other], name: "home" })
```

JADE のメインコンテナーとも組み合わせられます。JADE の側では `jade.core.replication.MainReplicationService` を動かしてください。

```shell
java -cp ... jade.Boot -backupmain -host 127.0.0.1 -port 1099 -local-port 1098 \
  -services "jade.core.mobility.AgentMobilityService;jade.core.event.NotificationService;jade.core.replication.MainReplicationService;jade.core.replication.AddressNotificationService"
```

- 予備は加わった順に並び、先頭から代わります。約 3 秒答えがなければ、いなくなったとみなします
- 代わると、参加しているコンテナーに知らせます。`Container.full` も JADE のコンテナーも、続きのまま移ります。知らせが届かなかったときのために、`Container.full` の `others` にも予備を書いておけます
- コンテナーとエージェントの居場所、口、トピックの購読は続きます
- DF の登録と購読、AMS に載せたよそのエージェントの説明は消えます。JADE と同じです。登録し直してください
- 予備でも自分のエージェントを動かせます。メインコンテナーが落ちると、そこにいたエージェントはいなくなります
- 止まっていた間に代わられたメインコンテナーは、動き出すと気付いて務めをやめ、予備になります。JADE のメインコンテナーは自分からはやめません
- ネットワークが切れて互いに見えなくなると、両方が務めることがあります。つながると、前からいたほうが譲ります。その間にそちらでした登録は残りません

## ほかのプラットフォームとやり取りする

`http` を書くと、JADE の標準の MTP と同じ、FIPA の HTTP の形で、ほかのプラットフォームとやり取りします。`Container.main` では `Platform` に、`Container.full` では `Door` に書きます。

```blood
let c = jade.Container.main(jade.Platform { listen, name: "home", http: .Some(jade.Http { listen: outside, host: "agents.example.com" }) })
```

住所は `http://agents.example.com:7778/acc` の形で、AMS の答えと、送るメッセージの送り主に付きます。相手には、住所の付いた宛先へ送ります。

```blood
let to = jade.acl.Aid { name: "alice@away", addresses: ["http://away.example.com:7778/acc"] }
```

- プラットフォームに口が 1 つあれば、ほかのコンテナーのエージェントも、そこを通してやり取りします。JADE に参加した `Container.full` を、JADE の側の口にもできます
- 届かなければ、AMS の名前の `FAILURE` が送り主に返ります。相手からのメッセージの宛先がいないときも、相手へ返します
- 封筒は、日本語の名前も JADE が読める形で書きます。DTD のある封筒、壊れた封筒、`max_bytes`（既定は 10 MiB）より長いものは断ります
- 暗号化（`https`）はなく、つないできた相手も確かめません。送り主の名前は偽れるので、信用できるネットワークだけで待ち受けてください
- JADE と違い、ほかのプラットフォームからの頼みで AMS が答えるのは、検索とプラットフォームの説明だけです。このプラットフォームのエージェントを名乗るものは断ります
- ほかのプラットフォームあてのメッセージの取り次ぎはしません
- JADE 4.6.0 は、内容の日本語を、何もしなければ `?` に変えて送ります。封筒の `payload-encoding` を `UTF-8` にすると、そのまま届きます。名前の日本語は、JADE からは送れません

## Java のオブジェクト

JADE のエージェントが `setContentObject` で載せた Java のオブジェクトは、`jade.java` で読めます。クラスは作らず、値だけを取り出します。

```blood
fn answer_object(m: jade.acl.Message) -> jade.acl.Message fails { jade.acl.Bad } {
    let reply = m.reply(.Inform)
    let .Binary(data) = m.content else { return reply }
    let d = jade.java.read(data)?
    if d.plain(d.root())? is .List(items) {
        reply.content = .Binary(jade.java.write(.Int(items.len().to_i32()))?)
    }
    reply
}
```

| Java の型 | `Plain` |
|---|---|
| 数と真偽の箱、`String`、`byte[]`、配列、`ArrayList`、`HashMap`、`Date` | 読み書きできます。書いたものは `getContentObject` で読めます |
| `LinkedList`、`HashSet`、`TreeMap`、`List.of` など | `List` か `Map` として読めます |
| 列挙と、`writeObject` を持たない自作のクラス | `Constant` か `Object` として読めます。書けません |
| 独自の並びで書くクラス（`LocalDate`、`BigDecimal` など） | `Document` から、書かれたままの並びを取り出せます |

入れ子の深さは 64、値の数は 100 万までです。
新しく作るエージェントどうしの約束には、言語によらない形を使ってください。

## 控えのあるエージェント

`jade.replica` は、同じエージェントを 2 つ以上のプロセスで動かします。代表だけが JADE とやり取りし、代表がいなくなると、控えが続きをします。
エージェントは、起きたことと今の状態から、新しい状態と、してほしいことを返す関数として書きます。

```blood
@derive(bind.Pack)
struct Count { seen: i64 }

/// 10 分のあいだ何も届かなければ終わる。
fn count(s: Count, e: jade.replica.Event) -> jade.replica.Next<Count> {
    let wants: Vec<jade.replica.Want> = [.SetAlarm { name: "quiet", after_ms: 600_000 }]
    match e {
        .Born { .. } => jade.replica.Next { state: Count { seen: s.seen }, wants },
        .Alarm { .. } => jade.replica.Next { state: Count { seen: s.seen }, wants: [.Finish] },
        .Message(m) => {
            let state = Count { seen: s.seen + 1 }
            let reply = m.reply(.Inform)
            reply.content = .Text("${state.seen}")
            wants.push(.Send(reply))
            jade.replica.Next { state, wants }
        },
    }
}

/// 2 つのプロセスで、`listen` と `peer` を入れ替え、片方だけ `first` を `true` にして動かす。`key` は両方で同じもの。
fn run_counter(config: jade.Config, listen: std.sys.SocketAddr, peer: std.sys.SocketAddr, key: [u8; 32], first: bool) -> Count needs { jade.wire.Wire, std.sys.Net, std.sys.Clock, std.sys.Random, std.tasks.Tasks, std.Log } fails { jade.Ended, jade.replica.Unheard } {
    let pair = jade.replica.Pair { name: "counter", kind: "example.Counter[version=1]", listen, peer, first, key: .Some(key) }
    jade.replica.run_events(config, pair, Count { seen: 0 }, { s, e => count(s, e) })?
}
```

代表は、1 つ片づけるごとに、新しい状態と送るものを控えに預けます。控えが受け取ってから、JADE に「届いた」と返し、送ります。
引き継ぐ控えは、代表の BackEnd をそのまま引き取るので、登録も、片づいていないメッセージも残っています。

| 起きること | 控えが 1 つ | 控えが 2 つ以上 |
|---|---|---|
| 代表が落ちる | `patience_ms`（既定は 5 秒）のあとに控えが引き継ぐ。届いていたメッセージも、順番のまま片づける | 同じ。残りが半分より多ければ、投票で 1 つを選ぶ |
| 控えが 1 つ落ちる | 代表は、次の 1 つを片づけずに待つ。その間のメッセージは JADE にたまる | 待たずに続ける |
| 止まっていた代表が戻る | 更新はすべて断られ、控えになる | 同じ |
| 半分以上が落ちる | （控えも代表もいなくなると）状態はなくなる | 戻って、残りの全員と話せるまで待つ。みんな落ちると、状態はなくなる |

どちらの場合も、次のことは残ります。

- 代表が落ちずに止まる、またはマシンごと消えると、引き継いだあとの最初の 1 通だけ、最長で約 60 秒遅れます。JADE が、前の接続をあきらめるまで待つためです
- JADE が、たまったものを配り直している途中で代表が落ちると、まれに 1 通を 2 回片づけます。JADE が、同じメッセージを別の番号で配り直すためです。困るエージェントは、処理したメッセージの番号（`conversation_id` など）を状態に入れて、重複を捨ててください
- 送ったものが届いたか分からないまま代表が落ち、BackEnd もなくなると、同じメッセージが 2 回届きます

控えを増やすには、`others` に残りのプロセスの `listen` を並べ、全部で 3 つか 5 つにします。始まるのは、全部がそろったときです。

`key` は、32 バイトの乱数です。同じ鍵を持つプロセスとだけ話し、やり取りに封をします（[Noise](https://noiseprotocol.org/noise.html) の `NNpsk0`。実装は未監査です）。
省くと、`listen` に届くだれもが状態を読み書きできるので、信用できるネットワークだけで使ってください。

頼めることは、次のとおりです。

| `Want` | |
|---|---|
| `Send` | 送る。自分あてなら、次に `Event.Message` として起きる |
| `SetAlarm`、`ClearAlarm` | 時間がたったら `Event.Alarm` を起こす。代表が替わっても残る |
| `Subscribe`、`Unsubscribe` | トピックに入る、出る。`Config.topics` が要る |
| `SendStanding`、`EndStanding` | 送って、BackEnd が作り直されたら送り直す。DF の購読に使う |
| `Finish` | 終わる。控えも一緒に終わる |

DF への頼みは、`jade.df.registering` や `jade.df.subscribing` で作ったメッセージを送り、返事を `jade.df.found` で読みます。

状態は 16 MiB までで、1 つ片づけるごとに丸ごと送ります。大きいときは `snapshot_every` を増やすと、間は出来事だけを送り、控えは引き継ぐときに関数をやり直して追いつきます。
同じ状態と出来事に違う結果を返す関数なら、引き継ぐときに気付いて止まります。

一時停止と、AMS からの作成には対応していません。

## WebAssembly のエージェント

`jade.wasm` は、WebAssembly で書いたエージェントを動かし、ほかのプラットフォームとの間で、状態を持ったまま移動させます。
モジュールとの約束も、移動の会話も、kijuky/jade の [`PROTOCOL.md`](https://github.com/kijuky/jade/blob/main/jade-wasm-common/PROTOCOL.md)（第 1 版）のとおりです。同じ約束を守る JADE や Pekko のホストと行き来できます。

WASM の実行環境は `jade.wasm.engine.Engine` の層として渡します。`jade.wasm.wasmtime` は、[Wasmtime](https://wasmtime.dev/) 48 の C API を使う層です。`include` と `libwasmtime.so` を `/usr/local` に置いてください。
モジュールに使えるのは、約束のとおり WebAssembly 2.0 の範囲（SIMD を含む）です。末尾呼び出し、例外、GC、スレッドなどを使うモジュールは、読み込むときに断ります。

見本の [`wasm_host`](examples/wasm_host) は、モジュールを起動し、同じモジュールのエージェントをほかのプラットフォームから受け入れます。

```shell
blood build wasm_host.main -o build/wasm_host
blood build counter --target wasm32-unknown-unknown --emit cdylib -o build/counter.wasm
build/wasm_host 127.0.0.1 1099 counter build/counter.wasm other-platform
```

- 何も書かなければ、移動してくるエージェントはすべて断ります。受け入れるのは、`Rule` に書いたプラットフォームから来る、SHA-256 の合うモジュールだけです。送り主の名前は偽れるので、信用できないネットワークでは、MTP の側で相手を確かめてください
- モジュールが使えるのは、申告したもの（`Need`）のうち、`Rule` で許したものだけです。自分で起動したものには、申告したものをすべて渡します
- AMS と DF には、`ams@platform` のように名指しで許したときだけ送れます。`*` や `@platform` には入りません。返事の宛先（`:reply-to`）も同じように見ます
- 相手を絞った権限（`@platform` や `echo@platform`）では、モジュールの書いた住所を使いません。ほかのプラットフォームへ送るときは、`host.locate("platform", ["http://..."])` で場所を教えてください。`*` は、書かれたとおりの住所に送るので、信用できるモジュールにだけ許してください
- 1 回の呼び出しは 5 秒とメモリ 16 MiB までで、超えたエージェントは終わります。送信は、1 回で 100 通と 1 MiB、1 分で 1000 通と 10 MiB までで、超えた分は断ります。記録も、別に数えて同じだけです。どれも `Limits` で変えられます
- AMS に種類の名前（`Host.classes`）で頼んで起動することもできます

エージェントは、`jade.wasm.agent` を使って Blood でも書けます。控えのあるエージェントと同じく、出来事と状態から、新しい状態と、してほしいことを返す関数にします。
移動で運ばれるのは、この状態だけです。

```blood
@derive(bind.Pack)
struct Tally { seen: u64 }

/// 1 通ごとに数え、`go` が届いたら `there` へ移る。
fn tally(s: Tally, e: jade.wasm.agent.Event, there: str) -> jade.wasm.agent.Next<Tally> {
    let .Message(m) = e else { return jade.wasm.agent.Next { state: s.clone() } }
    let state = Tally { seen: s.seen + 1 }
    if m.text() == "go" { return jade.wasm.agent.Next { state, wants: [.Move(jade.acl.Aid.of(there))] } }
    let reply = m.reply(.Inform)
    reply.content = .Text("${state.seen}")
    jade.wasm.agent.Next { state, wants: [.Send(reply)] }
}
```

モジュールの公開のしかたは、見本の [`counter`](examples/counter) を見てください。できるモジュールは約 150KB で、JVM の上の実行環境でもそのまま動きます。
状態は移動先に見え、書き換えられるので、鍵やパスワードを入れないでください。

- 時間待ちはできません。動くのは、メッセージが届いたときだけです。約束に、まだその機能がないためです
- 移動の途中でどちらかのプロセスが落ちると、そこに居たエージェントは失われます
- ほかのプラットフォームとの間では、JADE 4.6.0 の HTTP の MTP が、ASCII のほかの文字を `?` に変えます。運ばれる状態と、元の名前から転送されるメッセージは Base64 なので変わりません。エージェントの名前は ASCII だけにしてください

## 接続の一時休止

`Config.drop_down_ms` を設定すると、その間何も流れなければ、メインコンテナーに BackEnd を残したまま接続を切ります（JADE の drop-down）。
送るものができるか、`Container.wake` を呼ぶと、つなぎ直します。

```blood
let c = jade.Container.new(jade.Config { addr, drop_down_ms: .Some(60_000) })
```

受け付けるのは、JADE の `BEManagementService` が動かす BackEnd だけです。メインコンテナーでこのサービスを動かし、その口につないでください。

```shell
java -cp ... jade.Boot -port 1099 -jade_imtp_leap_nio_BEManagementService_local-port 2099 \
  -services "jade.core.event.NotificationService;jade.imtp.leap.nio.BEManagementService"
```

- 休む間に届いたメッセージは BackEnd にたまり、つなぎ直すまで届きません。JADE の側から起こす手段はないので、受け取りたいときは `wake` を呼んでください
- たまり始めてから `max_disconnection_ms` のうちにつなぎ直さなければ、BackEnd はあきらめて終わり、たまっていた分は送り主に失敗として返ります

## TLS

接続は `jade.wire.Wire` のサービスが張り、何も選ばなければ平文の TCP になります。`jade.tls.Secure` を渡すと TLS で包みます。
TLS の実装も差し替えられるので、`tls.Tls` の層を一緒に渡します。

```blood
provide {
    std.tasks.PoolTasks,
    tls.openssl.Sys,
    tls.openssl.Live,
    jade.tls.Secure(move name, move trusted),
} { .. }
```

`tls.openssl.Live` のほか、Blood だけで書かれた `tls.Unaudited` でも、本物の JADE につながることを確かめました。
どちらも、作者が「早期の版で未監査、本番では使わないこと」としているものです。

JADE の側は、鍵を持たせて `JICPSPeer` で待ち受けます。鍵の形式は JKS だけです。

```shell
java -Djavax.net.ssl.keyStore=server.jks -Djavax.net.ssl.keyStorePassword=... \
  -cp ... jade.Boot -port 1099 -icps "jade.imtp.leap.JICP.JICPSPeer(1099)"
```

- つなぐ側は、証明書の発行元と名前（SAN）を確かめ、合わなければつなぎません。切れてつなぎ直すときも、毎回確かめます

### こちらの証明書を見せる

証明書を見せた相手だけを受け入れる JADE にも、つなげます。`tls.openssl` の代わりに `jade.tls.mutual` を渡し、`Config.managed` を `true` にしてください。

```blood
provide { jade.tls.mutual.Sys } {
    let me = jade.tls.mutual.Identity.from_pem(certificate_pem, key_pem)?
    provide { jade.tls.mutual.Live(move me), jade.tls.Secure(move name, move trusted) } {
        // jade.Config { addr, managed: true } で Container.new して run する
    }
}
```

- JADE で証明書を求められるのは、`BEManagementService` の `ssl` の口だけです。`JICPSPeer` は求めません
- 受け入れる証明書は、JADE の `javax.net.ssl.trustStore` に入れます。鍵も、信用する証明書も、JKS の形だけです
- 証明書の PEM は、自分のものを先頭に、途中の発行元を並べます。鍵は、暗号化していない PEM です
- 鍵が証明書と合わなければ `BadIdentity` で、つなぐ前に失敗します。JADE に断られると、`Ended.Unreachable` に、TLS の警告の番号（証明書がなければ 116、信用されなければ 46 など）が入ります

```shell
java -Djavax.net.ssl.keyStore=server.jks -Djavax.net.ssl.keyStorePassword=... \
  -Djavax.net.ssl.trustStore=friends.jks -Djavax.net.ssl.trustStorePassword=... -cp ... \
  jade.Boot -port 1099 -services "jade.core.event.NotificationService;jade.imtp.leap.nio.BEManagementService" \
  -jade_imtp_leap_nio_BEManagementService_accept "ssl(2099)"

build/echo_tls 127.0.0.1 2099 blood jade.example.com server.pem blood.pem blood.key
```
- 鍵を持たせない `JICPSPeer` は、今の Java が使わせない古い暗号だけで待ち受けるので、つながりません

## できること

| 項目 | 状態 |
|---|---|
| エージェントの登録と終了、メッセージの送受信 | できます |
| 条件に合うメッセージだけを先に受け取る（`receive_where`） | できます |
| 同じコンテナーの中のエージェントへの配送 | できます |
| 切れた接続のつなぎ直し、届いたか分からないコマンドの再送、二重の受け取りの防止 | できます |
| JADE が起動し直したあとの、BackEnd の作り直しと再登録 | できます |
| メインコンテナーからの、エージェントやコンテナーの終了 | できます |
| DF へのサービスの登録と検索（`jade.df`） | できます |
| DF の新着、変更、取り消しの知らせ（`jade.df.subscribe`） | できます。JADE が起動し直しても続き、そのとき合うものがもう 1 度届きます |
| Java のオブジェクトの読み書き（`jade.java`） | できます。書けるのは、よく使う型だけです |
| 控えによる引き継ぎ（`jade.replica`） | できます。控えは 1 つでも、2 つ以上でも構いません |
| WebAssembly のエージェントと、その移動（`jade.wasm`） | できます |
| 通常のコンテナーとしての参加（`Container.full`） | できます |
| メインコンテナー（`Container.main`） | できます。AMS と DF も動きます。予備のメインコンテナーも作れます（DF の登録は引き継ぎません） |
| ほかのプラットフォームとのやり取り（`Http`） | できます。HTTP だけです |
| トピックの購読と、トピックへの送信（`subscribe`、`Aid.topic`） | できます。JADE の側で `TopicManagementService` を動かしてください |
| AMS からの、エージェントの作成（`next_birth`） | できます。種類は `example.Echo[runtime=blood,version=1.2]` のように、条件を付けて頼めます |
| AMS からの、一時停止と再開 | できます。止まるのは、次に受信するところです |
| 複数の住所を持つメインコンテナー | できます。JADE と同じく、移るのは BackEnd を作るときだけです |
| TLS（`jade.tls`） | できます。TLS 1.3 だけです |
| FrontEnd の証明書を求める JADE への接続（`jade.tls.mutual`） | できます |
| 接続の一時休止（`drop_down_ms`） | できます。つなぎ先は `BEManagementService` の口です |
| 圧縮したパケット | 届けば読みます。送るのは、`Door.compress` か `Platform.compress` を設定したときだけです。JADE 4.6.0 は圧縮を読めないので、参加するコンテナーがどれも、このパッケージのもののときに使ってください |

接続がつながるのと同時にメッセージが届くと、JADE 4.6.0 の側が固まり、その BackEnd が使えなくなることが、まれにあります（[kijuky/jade#17](https://github.com/kijuky/jade/issues/17)）。
FrontEnd の側からは避けられません。

文字列の内容は UTF-8 で送ります。JADE は JVM の既定の文字コードで読むので、JADE の側も UTF-8 にしてください。

## パッケージ

| パッケージ | 内容 | 分けた理由 |
|---|---|---|
| [`jade`](jade) | コンテナー、エージェント、DF、トピック | 使う人が依存する API |
| [`jade.acl`](jade/acl) | AID と ACL メッセージ | API にも内部にも出てくる型。権限は要らない |
| [`jade.wire`](jade/wire) | 1 本の接続と待ち受け、既定の TCP | 差し替える層が、`jade` の全体に依存しないように |
| [`jade.tls`](jade/tls) | 接続を TLS で包む層 | 平文で使う人に、`tls` への依存と権限を求めないように |
| [`jade.tls.mutual`](jade/tls/mutual) | こちらの証明書も見せる、OpenSSL の `tls.Tls` の層 | OpenSSL の FFI を、証明書を見せる人にだけ求めるように |
| [`jade.java`](jade/java) | Java の直列化の読み書き | Java の相手と話さない人には要らない。権限も要らない |
| [`jade.replica`](jade/replica) | 控えのあるエージェント | 控えとの接続の鍵を作るのに、乱数の権限が要る |
| [`jade.acl.text`](jade/acl/text) | ACL メッセージと AID の、文字列の形 | WASM のモジュールの中でも使うので、権限を求めないように |
| [`jade.wasm`](jade/wasm) | WebAssembly のエージェントのホストと、移動 | 会話の ID を作るのに、乱数の権限が要る |
| [`jade.wasm.engine`](jade/wasm/engine)、[`jade.wasm.wasmtime`](jade/wasm/wasmtime) | WASM の実行環境の形と、Wasmtime の層 | Wasmtime の FFI を、使う人にだけ求めるように |
| [`jade.wasm.agent`](jade/wasm/agent) | エージェントを WebAssembly のモジュールとして書くもの | モジュールの中だけで使う |
| [`jade.internal`](jade/internal) | JICP、LEAP の符号化、2 本の接続の管理、通常のコンテナーとしての参加、メインコンテナーの名簿、控えとの接続の封 | 約束なしに変えるもの。外からは依存できない |
| [`jade.internal.bytes`](jade/internal/bytes) | Java の `DataOutputStream` の形の、バイトの並び | `jade.java` が、通信の権限を持つ `jade.internal` に依存しなくて済むように |
| [`jade.internal.kind`](jade/internal/kind)、[`jade.internal.sl`](jade/internal/sl) | 種類の名前と、SL の読み書き | 権限の要らないパッケージからも使うため |
| [`jade.internal.mtp`](jade/internal/mtp) | ほかのプラットフォームとの、封筒の XML と HTTP の形 | 外から届くものを読むので、権限を持たせないように。Blood に付属する `xml` に依存する |
| [`counter`](examples/counter)、[`wasm_host`](examples/wasm_host) | WebAssembly の見本 | Wasmtime が、見本にだけ要る |
| [`echo`](examples/echo)、[`echo_tcp`](examples/echo_tcp)、[`echo_tls`](examples/echo_tls) | 見本 | 環境変数や標準出力の権限と、OpenSSL の FFI は、見本にだけ要る |
| [`probe`](it/probe) | 結合テストのエージェント | テストにだけ要る |

## 結合テスト

[`it`](it) は独立した sbt のプロジェクトで、Maven Central の [`jade-4.6.0`](https://central.sonatype.com/artifact/io.github.kijuky/jade-4.6.0) を起動し、見本と [`probe`](it/probe) をつないで確かめます。TLS の鍵は、テストのたびに作ります。
WASM のエージェントを動かす JADE の側はまだ公開されていないので、サブモジュールの `it/jade`（kijuky/jade のコミット）のソースから作ります。

```shell
blood build echo_tcp.main -o build/echo_tcp
blood build echo_tls.main -o build/echo_tls # OpenSSL 3 の開発用のファイルが要る
blood build probe.main -o build/probe
blood build wasm_host.main -o build/wasm_host # Wasmtime の C API が要る
blood build counter --target wasm32-unknown-unknown --emit cdylib -o build/counter.wasm # clang と wasm-ld が要る
git submodule update --init
cd it && sbt testFull
```

代表をでたらめな時に落とすテストは、環境変数 `TWIN_CRASHES`（控えが 1 つ、既定は 5 回）と `TRIO_CRASHES`（控えが 2 つ、既定は 6 回）で、落とす回数を変えられます。

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)。JADE 4.6.0 のソースを参照して書いています。
