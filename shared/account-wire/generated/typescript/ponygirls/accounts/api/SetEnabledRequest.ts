import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SetEnabledRequest implements BaboonGeneratedLatest {
    private readonly _enabled: boolean;

    constructor(enabled: boolean) {
        this._enabled = enabled
    }

    public get enabled(): boolean {
        return this._enabled;
    }

    public toJSON(): Record<string, unknown> {
        return {
            enabled: this._enabled
        };
    }

    public with(overrides: {enabled?: boolean}): SetEnabledRequest {
        return new SetEnabledRequest(
            'enabled' in overrides ? overrides.enabled! : this._enabled
        );
    }

    public static fromPlain(obj: {enabled: boolean}): SetEnabledRequest {
        return new SetEnabledRequest(
            obj.enabled
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetEnabledRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetEnabledRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetEnabledRequest'
    public baboonTypeIdentifier() {
        return SetEnabledRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SetEnabledRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SetEnabledRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SetEnabledRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SetEnabledRequest_JsonCodec {
        return SetEnabledRequest_JsonCodec.instance
    }
    public static binCodec(): SetEnabledRequest_UEBACodec {
        return SetEnabledRequest_UEBACodec.instance
    }
}

export class SetEnabledRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SetEnabledRequest): unknown {
        if (this !== SetEnabledRequest_JsonCodec.lazyInstance.value) {
          return SetEnabledRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "enabled": value.enabled,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SetEnabledRequest {
        if (this !== SetEnabledRequest_JsonCodec .lazyInstance.value) {
            return SetEnabledRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SetEnabledRequest (
            obj["enabled"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetEnabledRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetEnabledRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetEnabledRequest'
    public baboonTypeIdentifier() {
        return SetEnabledRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetEnabledRequest_JsonCodec())
    public static get instance(): SetEnabledRequest_JsonCodec {
        return SetEnabledRequest_JsonCodec.lazyInstance.value
    }
}

export class SetEnabledRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SetEnabledRequest, writer: BaboonBinWriter): void {
        if (this !== SetEnabledRequest_UEBACodec.lazyInstance.value) {
            SetEnabledRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enabled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.enabled);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SetEnabledRequest {
        if (this !== SetEnabledRequest_UEBACodec .lazyInstance.value) {
            return SetEnabledRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const enabled = BinTools.readBool(reader);
        return new SetEnabledRequest(
            enabled,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetEnabledRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetEnabledRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetEnabledRequest'
    public baboonTypeIdentifier() {
        return SetEnabledRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetEnabledRequest_UEBACodec())
    public static get instance(): SetEnabledRequest_UEBACodec {
        return SetEnabledRequest_UEBACodec.lazyInstance.value
    }
}