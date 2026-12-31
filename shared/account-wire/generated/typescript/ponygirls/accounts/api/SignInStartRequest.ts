import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SignInStartRequest implements BaboonGeneratedLatest {
    private readonly _returnTo: string;

    constructor(returnTo: string) {
        this._returnTo = returnTo
    }

    public get returnTo(): string {
        return this._returnTo;
    }

    public toJSON(): Record<string, unknown> {
        return {
            returnTo: this._returnTo
        };
    }

    public with(overrides: {returnTo?: string}): SignInStartRequest {
        return new SignInStartRequest(
            'returnTo' in overrides ? overrides.returnTo! : this._returnTo
        );
    }

    public static fromPlain(obj: {returnTo: string}): SignInStartRequest {
        return new SignInStartRequest(
            obj.returnTo
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStartRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStartRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStartRequest'
    public baboonTypeIdentifier() {
        return SignInStartRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignInStartRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignInStartRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignInStartRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignInStartRequest_JsonCodec {
        return SignInStartRequest_JsonCodec.instance
    }
    public static binCodec(): SignInStartRequest_UEBACodec {
        return SignInStartRequest_UEBACodec.instance
    }
}

export class SignInStartRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignInStartRequest): unknown {
        if (this !== SignInStartRequest_JsonCodec.lazyInstance.value) {
          return SignInStartRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "returnTo": value.returnTo,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignInStartRequest {
        if (this !== SignInStartRequest_JsonCodec .lazyInstance.value) {
            return SignInStartRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignInStartRequest (
            obj["returnTo"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStartRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStartRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStartRequest'
    public baboonTypeIdentifier() {
        return SignInStartRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInStartRequest_JsonCodec())
    public static get instance(): SignInStartRequest_JsonCodec {
        return SignInStartRequest_JsonCodec.lazyInstance.value
    }
}

export class SignInStartRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignInStartRequest, writer: BaboonBinWriter): void {
        if (this !== SignInStartRequest_UEBACodec.lazyInstance.value) {
            SignInStartRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.returnTo);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.returnTo);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignInStartRequest {
        if (this !== SignInStartRequest_UEBACodec .lazyInstance.value) {
            return SignInStartRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const returnTo = BinTools.readString(reader);
        return new SignInStartRequest(
            returnTo,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInStartRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInStartRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInStartRequest'
    public baboonTypeIdentifier() {
        return SignInStartRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInStartRequest_UEBACodec())
    public static get instance(): SignInStartRequest_UEBACodec {
        return SignInStartRequest_UEBACodec.lazyInstance.value
    }
}