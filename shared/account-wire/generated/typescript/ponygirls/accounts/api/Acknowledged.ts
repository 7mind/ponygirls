import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Acknowledged implements BaboonGeneratedLatest {
    private readonly _ok: boolean;

    constructor(ok: boolean) {
        this._ok = ok
    }

    public get ok(): boolean {
        return this._ok;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ok: this._ok
        };
    }

    public with(overrides: {ok?: boolean}): Acknowledged {
        return new Acknowledged(
            'ok' in overrides ? overrides.ok! : this._ok
        );
    }

    public static fromPlain(obj: {ok: boolean}): Acknowledged {
        return new Acknowledged(
            obj.ok
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Acknowledged.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Acknowledged.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Acknowledged'
    public baboonTypeIdentifier() {
        return Acknowledged.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Acknowledged.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Acknowledged.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Acknowledged.BaboonMinReaderVersions
    }
    public static jsonCodec(): Acknowledged_JsonCodec {
        return Acknowledged_JsonCodec.instance
    }
    public static binCodec(): Acknowledged_UEBACodec {
        return Acknowledged_UEBACodec.instance
    }
}

export class Acknowledged_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Acknowledged): unknown {
        if (this !== Acknowledged_JsonCodec.lazyInstance.value) {
          return Acknowledged_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ok": value.ok,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Acknowledged {
        if (this !== Acknowledged_JsonCodec .lazyInstance.value) {
            return Acknowledged_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Acknowledged (
            obj["ok"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Acknowledged_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Acknowledged_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Acknowledged'
    public baboonTypeIdentifier() {
        return Acknowledged_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Acknowledged_JsonCodec())
    public static get instance(): Acknowledged_JsonCodec {
        return Acknowledged_JsonCodec.lazyInstance.value
    }
}

export class Acknowledged_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Acknowledged, writer: BaboonBinWriter): void {
        if (this !== Acknowledged_UEBACodec.lazyInstance.value) {
            Acknowledged_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.ok);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.ok);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Acknowledged {
        if (this !== Acknowledged_UEBACodec .lazyInstance.value) {
            return Acknowledged_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ok = BinTools.readBool(reader);
        return new Acknowledged(
            ok,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Acknowledged_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Acknowledged_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Acknowledged'
    public baboonTypeIdentifier() {
        return Acknowledged_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Acknowledged_UEBACodec())
    public static get instance(): Acknowledged_UEBACodec {
        return Acknowledged_UEBACodec.lazyInstance.value
    }
}