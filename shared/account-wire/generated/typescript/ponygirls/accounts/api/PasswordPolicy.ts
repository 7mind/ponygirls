import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class PasswordPolicy implements BaboonGeneratedLatest {
    private readonly _minLength: number;
    private readonly _maxLength: number;

    constructor(minLength: number, maxLength: number) {
        this._minLength = minLength
        this._maxLength = maxLength
    }

    public get minLength(): number {
        return this._minLength;
    }
    public get maxLength(): number {
        return this._maxLength;
    }

    public toJSON(): Record<string, unknown> {
        return {
            minLength: this._minLength,
            maxLength: this._maxLength
        };
    }

    public with(overrides: {minLength?: number; maxLength?: number}): PasswordPolicy {
        return new PasswordPolicy(
            'minLength' in overrides ? overrides.minLength! : this._minLength,
            'maxLength' in overrides ? overrides.maxLength! : this._maxLength
        );
    }

    public static fromPlain(obj: {minLength: number; maxLength: number}): PasswordPolicy {
        return new PasswordPolicy(
            obj.minLength,
            obj.maxLength
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PasswordPolicy.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PasswordPolicy.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PasswordPolicy'
    public baboonTypeIdentifier() {
        return PasswordPolicy.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return PasswordPolicy.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return PasswordPolicy.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return PasswordPolicy.BaboonMinReaderVersions
    }
    public static jsonCodec(): PasswordPolicy_JsonCodec {
        return PasswordPolicy_JsonCodec.instance
    }
    public static binCodec(): PasswordPolicy_UEBACodec {
        return PasswordPolicy_UEBACodec.instance
    }
}

export class PasswordPolicy_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PasswordPolicy): unknown {
        if (this !== PasswordPolicy_JsonCodec.lazyInstance.value) {
          return PasswordPolicy_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "minLength": value.minLength,
            "maxLength": value.maxLength,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PasswordPolicy {
        if (this !== PasswordPolicy_JsonCodec .lazyInstance.value) {
            return PasswordPolicy_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PasswordPolicy (
            BaboonJsonDecode.i32(obj["minLength"]),
            BaboonJsonDecode.i32(obj["maxLength"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PasswordPolicy_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PasswordPolicy_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PasswordPolicy'
    public baboonTypeIdentifier() {
        return PasswordPolicy_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PasswordPolicy_JsonCodec())
    public static get instance(): PasswordPolicy_JsonCodec {
        return PasswordPolicy_JsonCodec.lazyInstance.value
    }
}

export class PasswordPolicy_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PasswordPolicy, writer: BaboonBinWriter): void {
        if (this !== PasswordPolicy_UEBACodec.lazyInstance.value) {
            PasswordPolicy_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.minLength);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxLength);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.minLength);
            BinTools.writeI32(writer, value.maxLength);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PasswordPolicy {
        if (this !== PasswordPolicy_UEBACodec .lazyInstance.value) {
            return PasswordPolicy_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const minLength = BinTools.readI32(reader);
        const maxLength = BinTools.readI32(reader);
        return new PasswordPolicy(
            minLength,
            maxLength,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PasswordPolicy_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return PasswordPolicy_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#PasswordPolicy'
    public baboonTypeIdentifier() {
        return PasswordPolicy_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PasswordPolicy_UEBACodec())
    public static get instance(): PasswordPolicy_UEBACodec {
        return PasswordPolicy_UEBACodec.lazyInstance.value
    }
}