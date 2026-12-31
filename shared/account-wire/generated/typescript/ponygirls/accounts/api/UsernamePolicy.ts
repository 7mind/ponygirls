import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class UsernamePolicy implements BaboonGeneratedLatest {
    private readonly _pattern: string;

    constructor(pattern: string) {
        this._pattern = pattern
    }

    public get pattern(): string {
        return this._pattern;
    }

    public toJSON(): Record<string, unknown> {
        return {
            pattern: this._pattern
        };
    }

    public with(overrides: {pattern?: string}): UsernamePolicy {
        return new UsernamePolicy(
            'pattern' in overrides ? overrides.pattern! : this._pattern
        );
    }

    public static fromPlain(obj: {pattern: string}): UsernamePolicy {
        return new UsernamePolicy(
            obj.pattern
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return UsernamePolicy.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return UsernamePolicy.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#UsernamePolicy'
    public baboonTypeIdentifier() {
        return UsernamePolicy.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return UsernamePolicy.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return UsernamePolicy.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return UsernamePolicy.BaboonMinReaderVersions
    }
    public static jsonCodec(): UsernamePolicy_JsonCodec {
        return UsernamePolicy_JsonCodec.instance
    }
    public static binCodec(): UsernamePolicy_UEBACodec {
        return UsernamePolicy_UEBACodec.instance
    }
}

export class UsernamePolicy_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UsernamePolicy): unknown {
        if (this !== UsernamePolicy_JsonCodec.lazyInstance.value) {
          return UsernamePolicy_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "pattern": value.pattern,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UsernamePolicy {
        if (this !== UsernamePolicy_JsonCodec .lazyInstance.value) {
            return UsernamePolicy_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UsernamePolicy (
            obj["pattern"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return UsernamePolicy_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return UsernamePolicy_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#UsernamePolicy'
    public baboonTypeIdentifier() {
        return UsernamePolicy_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UsernamePolicy_JsonCodec())
    public static get instance(): UsernamePolicy_JsonCodec {
        return UsernamePolicy_JsonCodec.lazyInstance.value
    }
}

export class UsernamePolicy_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UsernamePolicy, writer: BaboonBinWriter): void {
        if (this !== UsernamePolicy_UEBACodec.lazyInstance.value) {
            UsernamePolicy_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.pattern);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.pattern);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UsernamePolicy {
        if (this !== UsernamePolicy_UEBACodec .lazyInstance.value) {
            return UsernamePolicy_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const pattern = BinTools.readString(reader);
        return new UsernamePolicy(
            pattern,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return UsernamePolicy_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return UsernamePolicy_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#UsernamePolicy'
    public baboonTypeIdentifier() {
        return UsernamePolicy_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UsernamePolicy_UEBACodec())
    public static get instance(): UsernamePolicy_UEBACodec {
        return UsernamePolicy_UEBACodec.lazyInstance.value
    }
}