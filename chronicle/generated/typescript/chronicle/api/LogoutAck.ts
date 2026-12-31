import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class LogoutAck implements BaboonGeneratedLatest {
    

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): LogoutAck {
        return new LogoutAck(
            
        );
    }

    public static fromPlain(obj: {}): LogoutAck {
        return new LogoutAck(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LogoutAck.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LogoutAck.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LogoutAck'
    public baboonTypeIdentifier() {
        return LogoutAck.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return LogoutAck.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return LogoutAck.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return LogoutAck.BaboonMinReaderVersions
    }
    public static jsonCodec(): LogoutAck_JsonCodec {
        return LogoutAck_JsonCodec.instance
    }
    public static binCodec(): LogoutAck_UEBACodec {
        return LogoutAck_UEBACodec.instance
    }
}

export class LogoutAck_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: LogoutAck): unknown {
        if (this !== LogoutAck_JsonCodec.lazyInstance.value) {
          return LogoutAck_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): LogoutAck {
        if (this !== LogoutAck_JsonCodec .lazyInstance.value) {
            return LogoutAck_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new LogoutAck (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LogoutAck_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LogoutAck_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LogoutAck'
    public baboonTypeIdentifier() {
        return LogoutAck_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LogoutAck_JsonCodec())
    public static get instance(): LogoutAck_JsonCodec {
        return LogoutAck_JsonCodec.lazyInstance.value
    }
}

export class LogoutAck_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: LogoutAck, writer: BaboonBinWriter): void {
        if (this !== LogoutAck_UEBACodec.lazyInstance.value) {
            LogoutAck_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): LogoutAck {
        if (this !== LogoutAck_UEBACodec .lazyInstance.value) {
            return LogoutAck_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new LogoutAck(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LogoutAck_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LogoutAck_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LogoutAck'
    public baboonTypeIdentifier() {
        return LogoutAck_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LogoutAck_UEBACodec())
    public static get instance(): LogoutAck_UEBACodec {
        return LogoutAck_UEBACodec.lazyInstance.value
    }
}