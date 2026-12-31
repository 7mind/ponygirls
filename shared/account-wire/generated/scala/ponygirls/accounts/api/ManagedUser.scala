import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class ManagedUser(
    id: String,
    login: Option[String],
    displayName: String,
    `type`: String,
    source: String,
    status: String,
    admin: Boolean,
    email: Option[String],
    createdAt: Option[String],
    createdVia: Option[String],
    createdBy: Option[String],
    approvedBy: Option[String],
    totpRequired: Option[Boolean],
    totpState: String,
    locked: Boolean,
    pendingEnrollment: Option[String],
    identities: Option[List[ManagedIdentity]],
    standing: Option[String],
    credentials: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ManagedUser.baboonDomainVersion
    override def baboonDomainIdentifier: String = ManagedUser.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ManagedUser.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ManagedUser.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ManagedUser.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ManagedUser.baboonMinReaderVersions
  }
  
  object ManagedUser {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#ManagedUser"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ManagedUser] = ManagedUser_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ManagedUser] = ManagedUser_UEBACodec.instance
  }
  
  object ManagedUser_JsonCodec extends BaboonJsonCodec.BaseGenerated[ManagedUser, BaboonJsonCodec[ManagedUser]] {
    def encode(ctx: BaboonCodecContext, value: ManagedUser): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "login" -> value.login.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "displayName" -> Json.fromString(value.displayName),
        "type" -> Json.fromString(value.`type`),
        "source" -> Json.fromString(value.source),
        "status" -> Json.fromString(value.status),
        "admin" -> Json.fromBoolean(value.admin),
        "email" -> value.email.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "createdAt" -> value.createdAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "createdVia" -> value.createdVia.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "createdBy" -> value.createdBy.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "approvedBy" -> value.approvedBy.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "totpRequired" -> value.totpRequired.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "totpState" -> Json.fromString(value.totpState),
        "locked" -> Json.fromBoolean(value.locked),
        "pendingEnrollment" -> value.pendingEnrollment.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "identities" -> value.identities.map(v => Json.fromValues(v.map(e => ManagedIdentity_JsonCodec.instance.encode(ctx, e)))).getOrElse(Json.Null),
        "standing" -> value.standing.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "credentials" -> value.credentials.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ManagedUser] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeOption(decodeString)(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            `type` <- getField(jsonObject, "type").flatMap(v => decodeString(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            status <- getField(jsonObject, "status").flatMap(v => decodeString(v.hcursor))
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            email <- getField(jsonObject, "email").flatMap(v => decodeOption(decodeString)(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            createdVia <- getField(jsonObject, "createdVia").flatMap(v => decodeOption(decodeString)(v.hcursor))
            createdBy <- getField(jsonObject, "createdBy").flatMap(v => decodeOption(decodeString)(v.hcursor))
            approvedBy <- getField(jsonObject, "approvedBy").flatMap(v => decodeOption(decodeString)(v.hcursor))
            totpRequired <- getField(jsonObject, "totpRequired").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            totpState <- getField(jsonObject, "totpState").flatMap(v => decodeString(v.hcursor))
            locked <- getField(jsonObject, "locked").flatMap(v => decodeBoolean(v.hcursor))
            pendingEnrollment <- getField(jsonObject, "pendingEnrollment").flatMap(v => decodeOption(decodeString)(v.hcursor))
            identities <- getField(jsonObject, "identities").flatMap(v => decodeOption(decodeList(ManagedIdentity_JsonCodec.circeDecoder))(v.hcursor))
            standing <- getField(jsonObject, "standing").flatMap(v => decodeOption(decodeString)(v.hcursor))
            credentials <- getField(jsonObject, "credentials").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield ManagedUser(id,login,displayName,`type`,source,status,admin,email,createdAt,createdVia,createdBy,approvedBy,totpRequired,totpState,locked,pendingEnrollment,identities,standing,credentials)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ManagedUser: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ManagedUser.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagedUser.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagedUser.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ManagedUser]] = Lazy(ManagedUser_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ManagedUser]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ManagedUser] = LazyInstance.value
  }
  
  
  object ManagedUser_UEBACodec extends BaboonBinCodec.BaseGenerated[ManagedUser, BaboonBinCodec[ManagedUser]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ManagedUser): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      var header: Byte = 0b0000000;
      
      if (ctx.useIndices) {
        header = (header | 0b0000001).toByte
        writer.writeByte(header.toInt)
        val writeMemoryStream = new ByteArrayOutputStream()
        try  {
          val fakeWriter = new LEDataOutputStream(writeMemoryStream)
          try {
            {
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // login: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.login.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.login.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // displayName: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.displayName)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // type: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.`type`)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // status: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.status)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // admin: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.admin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // email: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.email.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.email.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.createdAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.createdAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdVia: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.createdVia.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.createdVia.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdBy: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.createdBy.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.createdBy.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // approvedBy: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.approvedBy.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.approvedBy.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // totpRequired: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.totpRequired.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.totpRequired.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // totpState: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.totpState)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // locked: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.locked)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // pendingEnrollment: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.pendingEnrollment.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.pendingEnrollment.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // identities: #opt[#lst[ponygirls.accounts.api/:#ManagedIdentity]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.identities.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.identities.get.size)
                value.identities.get.foreach {
                  i =>
                    ManagedIdentity_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // standing: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.standing.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.standing.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // credentials: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.credentials.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.credentials.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
          } finally {
            fakeWriter.close()
          }
          writeMemoryStream.flush()
          writer.write(writeMemoryStream.toByteArray)
        } finally {
            writeMemoryStream.close()
        }
      } else {
        writer.writeByte(header.toInt)
        BaboonBinTools.writeString(writer, value.id)
        if (value.login.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.login.get)
        }
        BaboonBinTools.writeString(writer, value.displayName)
        BaboonBinTools.writeString(writer, value.`type`)
        BaboonBinTools.writeString(writer, value.source)
        BaboonBinTools.writeString(writer, value.status)
        writer.writeBoolean(value.admin)
        if (value.email.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.email.get)
        }
        if (value.createdAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.createdAt.get)
        }
        if (value.createdVia.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.createdVia.get)
        }
        if (value.createdBy.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.createdBy.get)
        }
        if (value.approvedBy.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.approvedBy.get)
        }
        if (value.totpRequired.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.totpRequired.get)
        }
        BaboonBinTools.writeString(writer, value.totpState)
        writer.writeBoolean(value.locked)
        if (value.pendingEnrollment.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.pendingEnrollment.get)
        }
        if (value.identities.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.identities.get.size)
          value.identities.get.foreach {
            i =>
              ManagedIdentity_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
        if (value.standing.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.standing.get)
        }
        if (value.credentials.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.credentials.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ManagedUser] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ManagedUser(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            login = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            displayName = _root_.ponygirls.wire.Ueba.string(wire),
            `type` = _root_.ponygirls.wire.Ueba.string(wire),
            source = _root_.ponygirls.wire.Ueba.string(wire),
            status = _root_.ponygirls.wire.Ueba.string(wire),
            admin = _root_.ponygirls.wire.Ueba.flag(wire),
            email = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            createdAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            createdVia = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            createdBy = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            approvedBy = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            totpRequired = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
            totpState = _root_.ponygirls.wire.Ueba.string(wire),
            locked = _root_.ponygirls.wire.Ueba.flag(wire),
            pendingEnrollment = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            identities = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ManagedIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get).toList)),
            standing = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            credentials = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // login: #opt[#str]
      // displayName: #str
      // type: #str
      // source: #str
      // status: #str
      // email: #opt[#str]
      // createdAt: #opt[#str]
      // createdVia: #opt[#str]
      // createdBy: #opt[#str]
      // approvedBy: #opt[#str]
      // totpRequired: #opt[#bit]
      // totpState: #str
      // pendingEnrollment: #opt[#str]
      // identities: #opt[#lst[ponygirls.accounts.api/:#ManagedIdentity]]
      // standing: #opt[#str]
      // credentials: #opt[#str]
      17
    }
  
    def baboonDomainVersion: String = ManagedUser.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagedUser.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagedUser.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ManagedUser]] = Lazy(ManagedUser_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ManagedUser]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ManagedUser] = LazyInstance.value
  }
}