import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait ErrorCode
  
  object ErrorCode extends BaboonEnum[ErrorCode] {
    case object BadEnvelope extends ErrorCode
    case object InvalidPath extends ErrorCode
    case object InvalidManifest extends ErrorCode
    case object InvalidRange extends ErrorCode
    case object InvalidTtl extends ErrorCode
    case object InvalidVisibility extends ErrorCode
    case object BadHost extends ErrorCode
    case object AmbiguousCredentials extends ErrorCode
    case object Unauthorized extends ErrorCode
    case object PasswordRequired extends ErrorCode
    case object PasswordInvalid extends ErrorCode
    case object GrantRequired extends ErrorCode
    case object GrantInvalid extends ErrorCode
    case object GrantExpired extends ErrorCode
    case object SessionNotOwned extends ErrorCode
    case object Forbidden extends ErrorCode
    case object TlsRequired extends ErrorCode
    case object NotFound extends ErrorCode
    case object DashboardDisabled extends ErrorCode
    case object ChunkConflict extends ErrorCode
    case object StateConflict extends ErrorCode
    case object HashMismatch extends ErrorCode
    case object IncompleteUpload extends ErrorCode
    case object Expired extends ErrorCode
    case object TooLarge extends ErrorCode
    case object QuotaExceeded extends ErrorCode
    case object SessionLimit extends ErrorCode
    case object RateLimited extends ErrorCode
    case object Unavailable extends ErrorCode
    case object UnsupportedVersion extends ErrorCode
    case object SearchUnavailable extends ErrorCode
    case object SearchNotReady extends ErrorCode
    case object NotEditable extends ErrorCode
    
    def parse(s: String): Option[ErrorCode] = {
      s match {
        case "BadEnvelope" => Some(BadEnvelope)
        case "InvalidPath" => Some(InvalidPath)
        case "InvalidManifest" => Some(InvalidManifest)
        case "InvalidRange" => Some(InvalidRange)
        case "InvalidTtl" => Some(InvalidTtl)
        case "InvalidVisibility" => Some(InvalidVisibility)
        case "BadHost" => Some(BadHost)
        case "AmbiguousCredentials" => Some(AmbiguousCredentials)
        case "Unauthorized" => Some(Unauthorized)
        case "PasswordRequired" => Some(PasswordRequired)
        case "PasswordInvalid" => Some(PasswordInvalid)
        case "GrantRequired" => Some(GrantRequired)
        case "GrantInvalid" => Some(GrantInvalid)
        case "GrantExpired" => Some(GrantExpired)
        case "SessionNotOwned" => Some(SessionNotOwned)
        case "Forbidden" => Some(Forbidden)
        case "TlsRequired" => Some(TlsRequired)
        case "NotFound" => Some(NotFound)
        case "DashboardDisabled" => Some(DashboardDisabled)
        case "ChunkConflict" => Some(ChunkConflict)
        case "StateConflict" => Some(StateConflict)
        case "HashMismatch" => Some(HashMismatch)
        case "IncompleteUpload" => Some(IncompleteUpload)
        case "Expired" => Some(Expired)
        case "TooLarge" => Some(TooLarge)
        case "QuotaExceeded" => Some(QuotaExceeded)
        case "SessionLimit" => Some(SessionLimit)
        case "RateLimited" => Some(RateLimited)
        case "Unavailable" => Some(Unavailable)
        case "UnsupportedVersion" => Some(UnsupportedVersion)
        case "SearchUnavailable" => Some(SearchUnavailable)
        case "SearchNotReady" => Some(SearchNotReady)
        case "NotEditable" => Some(NotEditable)
        case _ => None
      }
    }
    
    def all: List[ErrorCode] = List(
      BadEnvelope,
      InvalidPath,
      InvalidManifest,
      InvalidRange,
      InvalidTtl,
      InvalidVisibility,
      BadHost,
      AmbiguousCredentials,
      Unauthorized,
      PasswordRequired,
      PasswordInvalid,
      GrantRequired,
      GrantInvalid,
      GrantExpired,
      SessionNotOwned,
      Forbidden,
      TlsRequired,
      NotFound,
      DashboardDisabled,
      ChunkConflict,
      StateConflict,
      HashMismatch,
      IncompleteUpload,
      Expired,
      TooLarge,
      QuotaExceeded,
      SessionLimit,
      RateLimited,
      Unavailable,
      UnsupportedVersion,
      SearchUnavailable,
      SearchNotReady,
      NotEditable
    ) 
  }
  
  object ErrorCode_JsonCodec extends BaboonJsonCodec.Base[ErrorCode, BaboonJsonCodec[ErrorCode]] {
    def encode(ctx: BaboonCodecContext, value: ErrorCode): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ErrorCode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ErrorCode.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ErrorCode: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ErrorCode: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ErrorCode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ErrorCode]] = Lazy(ErrorCode_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ErrorCode]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ErrorCode] = LazyInstance.value
  }
  
  
  object ErrorCode_UEBACodec extends BaboonBinCodec.Base[ErrorCode, BaboonBinCodec[ErrorCode]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ErrorCode): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ErrorCode.BadEnvelope => writer.writeByte(0)
        case ErrorCode.InvalidPath => writer.writeByte(1)
        case ErrorCode.InvalidManifest => writer.writeByte(2)
        case ErrorCode.InvalidRange => writer.writeByte(3)
        case ErrorCode.InvalidTtl => writer.writeByte(4)
        case ErrorCode.InvalidVisibility => writer.writeByte(5)
        case ErrorCode.BadHost => writer.writeByte(6)
        case ErrorCode.AmbiguousCredentials => writer.writeByte(7)
        case ErrorCode.Unauthorized => writer.writeByte(8)
        case ErrorCode.PasswordRequired => writer.writeByte(9)
        case ErrorCode.PasswordInvalid => writer.writeByte(10)
        case ErrorCode.GrantRequired => writer.writeByte(11)
        case ErrorCode.GrantInvalid => writer.writeByte(12)
        case ErrorCode.GrantExpired => writer.writeByte(13)
        case ErrorCode.SessionNotOwned => writer.writeByte(14)
        case ErrorCode.Forbidden => writer.writeByte(15)
        case ErrorCode.TlsRequired => writer.writeByte(16)
        case ErrorCode.NotFound => writer.writeByte(17)
        case ErrorCode.DashboardDisabled => writer.writeByte(18)
        case ErrorCode.ChunkConflict => writer.writeByte(19)
        case ErrorCode.StateConflict => writer.writeByte(20)
        case ErrorCode.HashMismatch => writer.writeByte(21)
        case ErrorCode.IncompleteUpload => writer.writeByte(22)
        case ErrorCode.Expired => writer.writeByte(23)
        case ErrorCode.TooLarge => writer.writeByte(24)
        case ErrorCode.QuotaExceeded => writer.writeByte(25)
        case ErrorCode.SessionLimit => writer.writeByte(26)
        case ErrorCode.RateLimited => writer.writeByte(27)
        case ErrorCode.Unavailable => writer.writeByte(28)
        case ErrorCode.UnsupportedVersion => writer.writeByte(29)
        case ErrorCode.SearchUnavailable => writer.writeByte(30)
        case ErrorCode.SearchNotReady => writer.writeByte(31)
        case ErrorCode.NotEditable => writer.writeByte(32)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ErrorCode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ErrorCode.BadEnvelope)
        case 1 => Right(ErrorCode.InvalidPath)
        case 2 => Right(ErrorCode.InvalidManifest)
        case 3 => Right(ErrorCode.InvalidRange)
        case 4 => Right(ErrorCode.InvalidTtl)
        case 5 => Right(ErrorCode.InvalidVisibility)
        case 6 => Right(ErrorCode.BadHost)
        case 7 => Right(ErrorCode.AmbiguousCredentials)
        case 8 => Right(ErrorCode.Unauthorized)
        case 9 => Right(ErrorCode.PasswordRequired)
        case 10 => Right(ErrorCode.PasswordInvalid)
        case 11 => Right(ErrorCode.GrantRequired)
        case 12 => Right(ErrorCode.GrantInvalid)
        case 13 => Right(ErrorCode.GrantExpired)
        case 14 => Right(ErrorCode.SessionNotOwned)
        case 15 => Right(ErrorCode.Forbidden)
        case 16 => Right(ErrorCode.TlsRequired)
        case 17 => Right(ErrorCode.NotFound)
        case 18 => Right(ErrorCode.DashboardDisabled)
        case 19 => Right(ErrorCode.ChunkConflict)
        case 20 => Right(ErrorCode.StateConflict)
        case 21 => Right(ErrorCode.HashMismatch)
        case 22 => Right(ErrorCode.IncompleteUpload)
        case 23 => Right(ErrorCode.Expired)
        case 24 => Right(ErrorCode.TooLarge)
        case 25 => Right(ErrorCode.QuotaExceeded)
        case 26 => Right(ErrorCode.SessionLimit)
        case 27 => Right(ErrorCode.RateLimited)
        case 28 => Right(ErrorCode.Unavailable)
        case 29 => Right(ErrorCode.UnsupportedVersion)
        case 30 => Right(ErrorCode.SearchUnavailable)
        case 31 => Right(ErrorCode.SearchNotReady)
        case 32 => Right(ErrorCode.NotEditable)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ErrorCode: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ErrorCode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ErrorCode]] = Lazy(ErrorCode_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ErrorCode]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ErrorCode] = LazyInstance.value
  }
}