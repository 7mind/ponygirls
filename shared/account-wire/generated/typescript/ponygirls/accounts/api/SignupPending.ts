import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SignupPending implements BaboonGeneratedLatest {
    private readonly _status: string;

    constructor(status: string) {
        this._status = status
    }

    public get status(): string {
        return this._status;
    }

    public toJSON(): Record<string, unknown> {
        return {
            status: this._status
        };
    }

    public with(overrides: {status?: string}): SignupPending {
        return new SignupPending(
            'status' in overrides ? overrides.status! : this._status
        );
    }

    public static fromPlain(obj: {status: string}): SignupPending {
        return new SignupPending(
            obj.status
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupPending.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupPending.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupPending'
    public baboonTypeIdentifier() {
        return SignupPending.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignupPending.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignupPending.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignupPending.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignupPending_JsonCodec {
        return SignupPending_JsonCodec.instance
    }
    public static binCodec(): SignupPending_UEBACodec {
        return SignupPending_UEBACodec.instance
    }
}

export class SignupPending_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignupPending): unknown {
        if (this !== SignupPending_JsonCodec.lazyInstance.value) {
          return SignupPending_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "status": value.status,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignupPending {
        if (this !== SignupPending_JsonCodec .lazyInstance.value) {
            return SignupPending_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignupPending (
            obj["status"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupPending_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupPending_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupPending'
    public baboonTypeIdentifier() {
        return SignupPending_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupPending_JsonCodec())
    public static get instance(): SignupPending_JsonCodec {
        return SignupPending_JsonCodec.lazyInstance.value
    }
}

export class SignupPending_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignupPending, writer: BaboonBinWriter): void {
        if (this !== SignupPending_UEBACodec.lazyInstance.value) {
            SignupPending_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.status);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.status);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignupPending {
        if (this !== SignupPending_UEBACodec .lazyInstance.value) {
            return SignupPending_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const status = BinTools.readString(reader);
        return new SignupPending(
            status,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupPending_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupPending_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupPending'
    public baboonTypeIdentifier() {
        return SignupPending_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupPending_UEBACodec())
    public static get instance(): SignupPending_UEBACodec {
        return SignupPending_UEBACodec.lazyInstance.value
    }
}