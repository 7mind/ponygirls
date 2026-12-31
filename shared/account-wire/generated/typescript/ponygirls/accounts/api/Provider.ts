import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Provider implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _label: string;

    constructor(name: string, label: string) {
        this._name = name
        this._label = label
    }

    public get name(): string {
        return this._name;
    }
    public get label(): string {
        return this._label;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            label: this._label
        };
    }

    public with(overrides: {name?: string; label?: string}): Provider {
        return new Provider(
            'name' in overrides ? overrides.name! : this._name,
            'label' in overrides ? overrides.label! : this._label
        );
    }

    public static fromPlain(obj: {name: string; label: string}): Provider {
        return new Provider(
            obj.name,
            obj.label
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Provider.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Provider.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Provider'
    public baboonTypeIdentifier() {
        return Provider.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Provider.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Provider.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Provider.BaboonMinReaderVersions
    }
    public static jsonCodec(): Provider_JsonCodec {
        return Provider_JsonCodec.instance
    }
    public static binCodec(): Provider_UEBACodec {
        return Provider_UEBACodec.instance
    }
}

export class Provider_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Provider): unknown {
        if (this !== Provider_JsonCodec.lazyInstance.value) {
          return Provider_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "label": value.label,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Provider {
        if (this !== Provider_JsonCodec .lazyInstance.value) {
            return Provider_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Provider (
            obj["name"] as string,
            obj["label"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Provider_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Provider_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Provider'
    public baboonTypeIdentifier() {
        return Provider_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Provider_JsonCodec())
    public static get instance(): Provider_JsonCodec {
        return Provider_JsonCodec.lazyInstance.value
    }
}

export class Provider_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Provider, writer: BaboonBinWriter): void {
        if (this !== Provider_UEBACodec.lazyInstance.value) {
            Provider_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.label);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.label);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Provider {
        if (this !== Provider_UEBACodec .lazyInstance.value) {
            return Provider_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const label = BinTools.readString(reader);
        return new Provider(
            name,
            label,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Provider_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Provider_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Provider'
    public baboonTypeIdentifier() {
        return Provider_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Provider_UEBACodec())
    public static get instance(): Provider_UEBACodec {
        return Provider_UEBACodec.lazyInstance.value
    }
}