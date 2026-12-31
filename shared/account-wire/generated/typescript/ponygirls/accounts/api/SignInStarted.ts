import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SignInStarted implements BaboonGeneratedLatest {
    private readonly _location: string;

    constructor(location: string) {
        this._location = location
    }

    public get location(): string {
        return this._location;
    }

    public toJSON(): Record<string, unknown> {
        return {
            location: this._location
        };
    }

    public with(overrides: {location?: string}): SignInStarted {
        return new SignInStarted(
            'location' in overrides ? overrides.location! : this._location
        );
    }

    public static fromPlain(obj: {location: string}): SignInStarted {
        return new SignInStarted(
            obj.location
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStarted.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStarted.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStarted'
    public baboonTypeIdentifier() {
        return SignInStarted.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignInStarted.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignInStarted.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignInStarted.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignInStarted_JsonCodec {
        return SignInStarted_JsonCodec.instance
    }
    public static binCodec(): SignInStarted_UEBACodec {
        return SignInStarted_UEBACodec.instance
    }
}

export class SignInStarted_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignInStarted): unknown {
        if (this !== SignInStarted_JsonCodec.lazyInstance.value) {
          return SignInStarted_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "location": value.location,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignInStarted {
        if (this !== SignInStarted_JsonCodec .lazyInstance.value) {
            return SignInStarted_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignInStarted (
            obj["location"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStarted_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStarted_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStarted'
    public baboonTypeIdentifier() {
        return SignInStarted_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInStarted_JsonCodec())
    public static get instance(): SignInStarted_JsonCodec {
        return SignInStarted_JsonCodec.lazyInstance.value
    }
}

export class SignInStarted_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignInStarted, writer: BaboonBinWriter): void {
        if (this !== SignInStarted_UEBACodec.lazyInstance.value) {
            SignInStarted_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.location);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.location);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignInStarted {
        if (this !== SignInStarted_UEBACodec .lazyInstance.value) {
            return SignInStarted_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const location = BinTools.readString(reader);
        return new SignInStarted(
            location,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStarted_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStarted_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStarted'
    public baboonTypeIdentifier() {
        return SignInStarted_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInStarted_UEBACodec())
    public static get instance(): SignInStarted_UEBACodec {
        return SignInStarted_UEBACodec.lazyInstance.value
    }
}