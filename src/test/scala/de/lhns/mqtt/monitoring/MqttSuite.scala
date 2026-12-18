package de.lhns.mqtt.monitoring

import com.comcast.ip4s.SocketAddress
import munit.FunSuite
import ox.*

import java.io.{DataInputStream, InputStream}
import java.net.{ServerSocket, Socket}
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class MqttSuite extends FunSuite {
  // Reads an MQTT 3.1.1 CONNECT and returns its (username, password).
  private def readCredentials(in: InputStream): (Option[String], Option[String]) = {
    val data = new DataInputStream(in)
    assertEquals(data.readUnsignedByte(), 0x10, "expected CONNECT")
    var remaining = 0
    var shift = 0
    var b = 0
    while {
      b = data.readUnsignedByte()
      remaining |= (b & 0x7f) << shift
      shift += 7
      (b & 0x80) != 0
    } do ()
    val body = new DataInputStream(new java.io.ByteArrayInputStream(data.readNBytes(remaining)))

    def string(): String = new String(body.readNBytes(body.readUnsignedShort()), StandardCharsets.UTF_8)

    string() // protocol name
    body.readUnsignedByte() // protocol level
    val flags = body.readUnsignedByte()
    body.readUnsignedShort() // keep alive
    string() // client id
    if ((flags & 0x04) != 0) { string(); string() } // will topic and message
    val username = Option.when((flags & 0x80) != 0)(string())
    val password = Option.when((flags & 0x40) != 0)(string())
    (username, password)
  }

  private def accept(server: ServerSocket): (Socket, (Option[String], Option[String])) = {
    val socket = server.accept()
    val credentials = readCredentials(socket.getInputStream)
    socket.getOutputStream.write(Array[Byte](0x20, 0x02, 0x00, 0x00)) // CONNACK accepted
    socket.getOutputStream.flush()
    (socket, credentials)
  }

  test("credentials are sent on automatic reconnect") {
    val server = new ServerSocket(0)
    server.setSoTimeout(10000)
    val config = Config(
      server = SocketAddress.fromString(s"127.0.0.1:${server.getLocalPort}").get,
      username = "user",
      password = "secret",
      maxCardinality = None,
      exportInterval = None,
      filters = Nil
    )
    try {
      val second = supervised {
        val mqtt = Mqtt(config)
        val firstConnect = fork(accept(server))
        mqtt.connect(Nil)
        val (first, firstCredentials) = firstConnect.join()
        assertEquals(firstCredentials, (Some("user"), Some("secret")))

        first.close() // the broker drops the connection
        val (second, secondCredentials) = accept(server)
        assertEquals(secondCredentials, (Some("user"), Some("secret")))
        // leave the scope (and disconnect) while connected, or the client keeps reconnecting after the test
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!mqtt.isConnected && System.nanoTime() < deadline) Thread.sleep(10)
        second
      }
      second.close()
    } finally server.close()
  }
}
