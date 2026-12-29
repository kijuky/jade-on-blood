# jade-on-blood

[Blood](https://github.com/anomalyco/blood) で書いた、[JADE](https://github.com/kijuky/jade) の分割コンテナー（split container）の FrontEnd です。
端末側を JVM なしのネイティブの実行ファイルにし、本物の JADE 4.6.0 のメインコンテナーにつなぎます。
Linux の x86_64 では、見本の実行ファイルは約 700KB で、libc のほかに要るものはありません。

試作の段階です。

## 使い方

Blood は [`package.blood`](package.blood) の `toolchain` の版を使います。

```shell
blood check && blood test
blood build echo.main -o build/echo
build/echo 127.0.0.1 1099 blood
```

`build/echo` は、受け取ったメッセージの頭に `echo:` を付けて返すエージェントです（[`src/echo.blood`](src/echo.blood)）。
内容が `stop` のメッセージで終わります。

接続は `run` が受け持ちます。自分の `scope` の中で `fork` し、エージェントが終わったら `stop` で終わらせます。

```blood
/// 5 秒のうちに届いた最初の依頼に、返事をする。
fn answer_once(c: jade.Container) needs { std.sys.Clock } fails { jade.Disconnected, jade.NoMessage, jade.Refused, jade.wire.Bad } {
    let me = c.register("blood")?
    defer c.deregister(move me)
    let m = me.receive_where(5000, { m => m.performative is .Request })?
    c.send(me, m.reply(.Inform))?
}

fn join(addr: std.sys.SocketAddr) needs { std.sys.Net, std.sys.Clock, std.tasks.Tasks, std.Log } fails { jade.Ended } {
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
| トピックの購読と、トピックへの送信（`subscribe`、`Aid.topic`） | できます。JADE の側で `TopicManagementService` を動かしてください |
| AMS からの、エージェントの作成（`next_birth`）、一時停止と再開 | できます。止まるのは、次に受信するところです |
| 複数の住所を持つメインコンテナー | できます。JADE と同じく、移るのは BackEnd を作るときだけです |
| DF の新着の知らせ（購読）、TLS | まだです |
| 接続の一時休止（drop-down）、圧縮したパケット | JADE の既定の構成が使わないので、作っていません |

文字列の内容は UTF-8 で送ります。JADE は JVM の既定の文字コードで読むので、JADE の側も UTF-8 にしてください。

## 作り

| ファイル | 内容 |
|---|---|
| [`wire.blood`](src/jade/wire.blood) | `writeUTF` などの、バイト列の部品 |
| [`aid.blood`](src/jade/aid.blood)、[`acl.blood`](src/jade/acl.blood) | AID と ACL メッセージ |
| [`jicp.blood`](src/jade/jicp.blood) | JICP のパケットと、両側がやり取りするコマンド |
| [`link.blood`](src/jade/link.blood) | BackEnd との接続を開いて、パケットを往復させる |
| [`out.blood`](src/jade/out.blood)、[`inp.blood`](src/jade/inp.blood) | 2 本の接続の、それぞれの受け持ちとつなぎ直し |
| [`resynch.blood`](src/jade/resynch.blood) | BackEnd が作り直されたときの、登録し直し |
| [`container.blood`](src/jade/container.blood) | `Container` と設定 |
| [`agent.blood`](src/jade/agent.blood) | エージェントの登録、送信、受信 |
| [`sl.blood`](src/jade/sl.blood) | 内容言語（FIPA-SL0）の読み書き |
| [`df.blood`](src/jade/df.blood) | DF へのサービスの登録と検索 |
| [`topic.blood`](src/jade/topic.blood) | トピックの購読 |
| [`birth.blood`](src/jade/birth.blood)、[`suspend.blood`](src/jade/suspend.blood) | AMS からの、エージェントの作成、一時停止と再開 |

## 結合テスト

[`it`](it) は独立した sbt のプロジェクトで、Maven Central の [`jade-4.6.0`](https://central.sonatype.com/artifact/io.github.kijuky/jade-4.6.0) を起動し、`build/echo` と、依頼のとおりに動く `build/probe`（[`src/probe.blood`](src/probe.blood)）をつないで確かめます。

```shell
blood build echo.main -o build/echo
blood build probe.main -o build/probe
cd it && sbt testFull
```

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)。JADE 4.6.0 のソースを参照して書いています。
