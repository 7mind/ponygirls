import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class EmptyRequest implements BaboonGeneratedLatest {
    

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): EmptyRequest {
        return new EmptyRequest(
            
        );
    }

    public static fromPlain(obj: {}): EmptyRequest {
        return new EmptyRequest(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EmptyRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return EmptyRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#EmptyRequest'
    public baboonTypeIdentifier() {
        return EmptyRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return EmptyRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return EmptyRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return EmptyRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): EmptyRequest_JsonCodec {
        return EmptyRequest_JsonCodec.instance
    }
    public static binCodec(): EmptyRequest_UEBACodec {
        return EmptyRequest_UEBACodec.instance
    }
}

export class EmptyRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EmptyRequest): unknown {
        if (this !== EmptyRequest_JsonCodec.lazyInstance.value) {
          return EmptyRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EmptyRequest {
        if (this !== EmptyRequest_JsonCodec .lazyInstance.value) {
            return EmptyRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new EmptyRequest (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EmptyRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return EmptyRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#EmptyRequest'
    public baboonTypeIdentifier() {
        return EmptyRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EmptyRequest_JsonCodec())
    public static get instance(): EmptyRequest_JsonCodec {
        return EmptyRequest_JsonCodec.lazyInstance.value
    }
}

export class EmptyRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: EmptyRequest, writer: BaboonBinWriter): void {
        if (this !== EmptyRequest_UEBACodec.lazyInstance.value) {
            EmptyRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): EmptyRequest {
        if (this !== EmptyRequest_UEBACodec .lazyInstance.value) {
            return EmptyRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new EmptyRequest(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EmptyRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return EmptyRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#EmptyRequest'
    public baboonTypeIdentifier() {
        return EmptyRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EmptyRequest_UEBACodec())
    public static get instance(): EmptyRequest_UEBACodec {
        return EmptyRequest_UEBACodec.lazyInstance.value
    }
}