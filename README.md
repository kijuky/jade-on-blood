# jade-on-blood

[Blood](https://github.com/anomalyco/blood) で書いた、[JADE](https://github.com/kijuky/jade) のコンテナーです。分割コンテナー（split container）の FrontEnd としても、通常のコンテナーとしても参加できます。
端末側を JVM なしのネイティブの実行ファイルにし、オリジナルの JADE 4.6.0 のメインコンテナーにつなぎます。メインコンテナーになり、オリジナルの JADE のコンテナーを受け入れることもできます。
Linux の x86_64 では、平文でつなぐサンプルの実行ファイルは約 2MB で、libc のほかに要るものはありません。

試作の段階です。

## 使い方

依存に加えます。Blood のバージョンは [`workspace.blood`](workspace.blood) の `toolchain` に合わせてください。

```blood
Package {
    name: "app"
    entry: "app.main"
    toolchain: "0.0.28"
    deps: [
        Dep { name: "jade", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade" }, caps: [.Net, .Clock, .Scheduler] }
        Dep { name: "jade.acl", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/acl" }, caps: [] }
        Dep { name: "jade.wire", source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", branch: "main", path: "jade/wire" }, caps: [.Net] }
    ]
    grants: [Grant { via: ["jade", "jade.internal"], source: .Git { url: "https://github.com/kijuky/jade-on-blood.git", path: "jade/internal" }, caps: [.Net, .Clock, .Scheduler] }]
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

サンプルの [`echo_tcp`](examples/echo_tcp) は、受け取ったメッセージの頭に `echo:` を付けて返します。

```shell
blood build echo_tcp.main -o build/echo_tcp
build/echo_tcp 127.0.0.1 1099 blood
```

## 説明

くわしくは [Wiki](https://github.com/kijuky/jade-on-blood/wiki) にあります。

| ページ | 内容 |
|---|---|
| [エージェントを書く](https://github.com/kijuky/jade-on-blood/wiki/エージェントを書く) | 依存、参加と返事、DF の通知、AMS から頼まれて作る |
| [できること](https://github.com/kijuky/jade-on-blood/wiki/できること) | 対応している機能と、JADE の側の注意 |
| [通常のコンテナー](https://github.com/kijuky/jade-on-blood/wiki/通常のコンテナー) | BackEnd を挟まずに参加し、ほかのコンテナーと直接やり取りする |
| [メインコンテナー](https://github.com/kijuky/jade-on-blood/wiki/メインコンテナー) | JVM なしで、プラットフォームを受け持つ |
| [ほかのプラットフォームとのやり取り](https://github.com/kijuky/jade-on-blood/wiki/ほかのプラットフォームとのやり取り) | HTTP、HTTPS、IIOP の MTP |
| [TLS](https://github.com/kijuky/jade-on-blood/wiki/TLS) | 接続を TLS で包む。こちらの証明書も見せられる |
| [ユーザーの認証と権限](https://github.com/kijuky/jade-on-blood/wiki/ユーザーの認証と権限) | JADE-S。ユーザー名とパスワードで確かめ、できることを決める |
| [接続の一時休止](https://github.com/kijuky/jade-on-blood/wiki/接続の一時休止) | 何も流れない間は、接続を切って休む |
| [Java のオブジェクト](https://github.com/kijuky/jade-on-blood/wiki/Java-のオブジェクト) | JADE が送る Java のオブジェクトを読み書きする |
| [レプリカエージェント](https://github.com/kijuky/jade-on-blood/wiki/レプリカエージェント) | プロセスが落ちても、別のプロセスが続きをする |
| [WebAssembly のエージェント](https://github.com/kijuky/jade-on-blood/wiki/WebAssembly-のエージェント) | 状態を持ったまま、ほかのプラットフォームへ移る |
| [パッケージ](https://github.com/kijuky/jade-on-blood/wiki/パッケージ) | パッケージの一覧と、分けた理由 |
| [結合テスト](https://github.com/kijuky/jade-on-blood/wiki/結合テスト) | オリジナルの JADE につなぐテストの動かし方 |

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)。JADE 4.6.0 のソースを参照して書いています。
