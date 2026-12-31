import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class PublicSetting implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _value: string;

    constructor(name: string, value: string) {
        this._name = name
        this._value = value
    }

    public get name(): string {
        return this._name;
    }
    public get value(): string {
        return this._value;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            value: this._value
        };
    }

    public with(overrides: {name?: string; value?: string}): PublicSetting {
        return new PublicSetting(
            'name' in overrides ? overrides.name! : this._name,
            'value' in overrides ? overrides.value! : this._value
        );
    }

    public static fromPlain(obj: {name: string; value: string}): PublicSetting {
        return new PublicSetting(
            obj.name,
            obj.value
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PublicSetting.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PublicSetting.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PublicSetting'
    public baboonTypeIdentifier() {
        return PublicSetting.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return PublicSetting.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return PublicSetting.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return PublicSetting.BaboonMinReaderVersions
    }
    public static jsonCodec(): PublicSetting_JsonCodec {
        return PublicSetting_JsonCodec.instance
    }
    public static binCodec(): PublicSetting_UEBACodec {
        return PublicSetting_UEBACodec.instance
    }
}

export class PublicSetting_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PublicSetting): unknown {
        if (this !== PublicSetting_JsonCodec.lazyInstance.value) {
          return PublicSetting_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "value": value.value,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PublicSetting {
        if (this !== PublicSetting_JsonCodec .lazyInstance.value) {
            return PublicSetting_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PublicSetting (
            obj["name"] as string,
            obj["value"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PublicSetting_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PublicSetting_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PublicSetting'
    public baboonTypeIdentifier() {
        return PublicSetting_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PublicSetting_JsonCodec())
    public static get instance(): PublicSetting_JsonCodec {
        return PublicSetting_JsonCodec.lazyInstance.value
    }
}

export class PublicSetting_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PublicSetting, writer: BaboonBinWriter): void {
        if (this !== PublicSetting_UEBACodec.lazyInstance.value) {
            PublicSetting_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.value);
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
            BinTools.writeString(writer, value.value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PublicSetting {
        if (this !== PublicSetting_UEBACodec .lazyInstance.value) {
            return PublicSetting_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const value = BinTools.readString(reader);
        return new PublicSetting(
            name,
            value,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PublicSetting_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PublicSetting_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PublicSetting'
    public baboonTypeIdentifier() {
        return PublicSetting_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PublicSetting_UEBACodec())
    public static get instance(): PublicSetting_UEBACodec {
        return PublicSetting_UEBACodec.lazyInstance.value
    }
}