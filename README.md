# jade-on-blood

[Blood](https://github.com/anomalyco/blood) で書いた、[JADE](https://github.com/kijuky/jade) の分割コンテナー（split container）の FrontEnd です。
端末側を JVM なしのネイティブの実行ファイルにし、本物の JADE 4.6.0 のメインコンテナーにつなぎます。
Linux の x86_64 では、平文でつなぐ見本の実行ファイルは約 750KB で、libc のほかに要るものはありません。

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
        Dep { name: "jade.wire", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wire" }, caps: [.Net] }
    ]
    grants: [Grant { via: ["jade", "jade.internal"], caps: [.Net, .Clock, .Scheduler] }]
}
```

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

`jade.replica` は、同じエージェントを 2 つのプロセスで動かします。代表だけが JADE とやり取りし、代表がいなくなると、控えが続きをします。
エージェントは、届いたものと今の状態から、新しい状態と、してほしいことを返す関数として書きます。

```blood
@derive(bind.Pack)
struct Count { seen: i64 }

fn count(s: Count, m: jade.acl.Message) -> jade.replica.Next<Count> {
    let state = Count { seen: s.seen + 1 }
    let reply = m.reply(.Inform)
    reply.content = .Text("${state.seen}")
    let wants: Vec<jade.replica.Want> = [.Send(reply)]
    if m.text() == "stop" { wants.push(.Finish) }
    jade.replica.Next { state, wants }
}

/// 2 つのプロセスで、`listen` と `peer` を入れ替え、片方だけ `first` を `true` にして動かす。
fn run_counter(config: jade.Config, listen: std.sys.SocketAddr, peer: std.sys.SocketAddr, first: bool) -> Count needs { jade.wire.Wire, std.sys.Net, std.sys.Clock, std.tasks.Tasks, std.Log } fails { jade.Ended, jade.replica.Unheard } {
    let pair = jade.replica.Pair { name: "counter", kind: "example.Counter[version=1]", listen, peer, first }
    jade.replica.run(config, pair, Count { seen: 0 }, { s, m => count(s, m) })?
}
```

代表は、1 通ごとに、新しい状態と送るものを控えに預けます。控えが受け取ってから、JADE に「届いた」と返し、送ります。
引き継ぐ控えは、代表の BackEnd をそのまま引き取るので、登録も、片づいていないメッセージも残っています。

| 起きること | どうなるか |
|---|---|
| 代表が落ちる | `patience_ms`（既定は 5 秒）のあとに控えが引き継ぐ。届いていたメッセージも、順番のまま片づける |
| 代表が落ちずに止まる、またはマシンごと消える | 引き継いだあとの最初の 1 通だけ、最長で約 60 秒遅れる。JADE が、前の接続をあきらめるまで待つため |
| 止まっていた代表が戻る | 更新はすべて断られ、控えになる |
| 控えが落ちる | 代表は、次の 1 通を片づけずに待つ。控えを動かし直すと続ける。その間のメッセージは JADE にたまる |
| 引き継いだ代表も、控えが戻る前に落ちる | 状態はなくなる。状態はメモリーにだけある |
| JADE が、たまったものを配り直している途中で代表が落ちる | まれに、1 通を 2 回片づける。JADE が、同じメッセージを別の番号で配り直すため |
| 送ったものが届いたか分からないまま代表が落ち、BackEnd もなくなる | 同じメッセージが 2 回届く |

- 2 つのプロセスの間の接続には、暗号も相手の確認もありません。信用できるネットワークだけで使ってください
- 2 回片づけては困るエージェントは、処理したメッセージの番号（`conversation_id` など）を状態に入れて、重複を捨ててください
- 状態は 16 MiB までです。1 通ごとに丸ごと送ります
- 自分自身への送信、DF、トピック、一時停止、AMS からの作成には、まだ対応していません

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
- `JICPSPeer` は、つないでくる側の証明書を求めません。つなげる相手を限るなら、ほかの方法と組み合わせてください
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
| 控えによる引き継ぎ（`jade.replica`） | できます。控えは 1 つです |
| トピックの購読と、トピックへの送信（`subscribe`、`Aid.topic`） | できます。JADE の側で `TopicManagementService` を動かしてください |
| AMS からの、エージェントの作成（`next_birth`） | できます。種類は `example.Echo[runtime=blood,version=1.2]` のように、条件を付けて頼めます |
| AMS からの、一時停止と再開 | できます。止まるのは、次に受信するところです |
| 複数の住所を持つメインコンテナー | できます。JADE と同じく、移るのは BackEnd を作るときだけです |
| TLS（`jade.tls`） | できます。TLS 1.3 だけです |
| FrontEnd の証明書を求める JADE への接続 | まだです |
| 接続の一時休止（`drop_down_ms`） | できます。つなぎ先は `BEManagementService` の口です |
| 圧縮したパケット | 作っていません。JADE 4.6.0 は、送るときも受けるときも圧縮を使わないためです。届いたら、接続を保ったまま断ります |

文字列の内容は UTF-8 で送ります。JADE は JVM の既定の文字コードで読むので、JADE の側も UTF-8 にしてください。

## パッケージ

| パッケージ | 内容 | 分けた理由 |
|---|---|---|
| [`jade`](jade) | コンテナー、エージェント、DF、トピック、控えによる引き継ぎ | 使う人が依存する API |
| [`jade.acl`](jade/acl) | AID と ACL メッセージ | API にも内部にも出てくる型。権限は要らない |
| [`jade.wire`](jade/wire) | メインコンテナーとの 1 本の接続と、既定の TCP | 差し替える層が、`jade` の全体に依存しないように |
| [`jade.tls`](jade/tls) | 接続を TLS で包む層 | 平文で使う人に、`tls` への依存と権限を求めないように |
| [`jade.java`](jade/java) | Java の直列化の読み書き | Java の相手と話さない人には要らない。権限も要らない |
| [`jade.internal`](jade/internal) | JICP、LEAP の符号化、SL、2 本の接続の管理 | 約束なしに変えるもの。外からは依存できない |
| [`jade.internal.bytes`](jade/internal/bytes) | Java の `DataOutputStream` の形の、バイトの並び | `jade.java` が、通信の権限を持つ `jade.internal` に依存しなくて済むように |
| [`echo`](examples/echo)、[`echo_tcp`](examples/echo_tcp)、[`echo_tls`](examples/echo_tls) | 見本 | 環境変数や標準出力の権限と、OpenSSL の FFI は、見本にだけ要る |
| [`probe`](it/probe) | 結合テストのエージェント | テストにだけ要る |

## 結合テスト

[`it`](it) は独立した sbt のプロジェクトで、Maven Central の [`jade-4.6.0`](https://central.sonatype.com/artifact/io.github.kijuky/jade-4.6.0) を起動し、見本と [`probe`](it/probe) をつないで確かめます。TLS の鍵は、テストのたびに作ります。

```shell
blood build echo_tcp.main -o build/echo_tcp
blood build echo_tls.main -o build/echo_tls # OpenSSL 3 の開発用のファイルが要る
blood build probe.main -o build/probe
cd it && sbt testFull
```

代表をでたらめな時に落とすテストは、環境変数 `TWIN_CRASHES` で落とす回数を変えられます（既定は 5 回）。

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)。JADE 4.6.0 のソースを参照して書いています。
