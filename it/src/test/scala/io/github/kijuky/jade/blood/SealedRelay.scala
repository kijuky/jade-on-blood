package io.github.kijuky.jade.blood

import java.net.Socket

/** 暗号化された接続を、中を読まずに中継します。 */
class SealedRelay(target: Int) extends Proxy(target) {

  // FrontEnd は、先に OUT をつなぐ
  override protected def identify(front: Socket, back: Socket): Side =
    if (isOpen(Side.Out)) Side.Inp else Side.Out

  // やり取りが止まっていれば、次に流れる返事は、1 度に読める
  override protected def pump(
      side: Side,
      from: Socket,
      to: Socket,
      answers: Boolean
  ): Unit = {
    val buffer = new Array[Byte](SealedRelay.BufferBytes)
    Iterator
      .continually(from.getInputStream.read(buffer))
      .takeWhile(read => read >= 0 && !(answers && lose(side)))
      .foreach(read => to.getOutputStream.write(buffer, 0, read))
  }
}

object SealedRelay {
  private val BufferBytes = 64 * 1024
}
