import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class ChangeEmailRequest implements BaboonGeneratedLatest {
    private readonly _email: string;

    constructor(email: string) {
        this._email = email
    }

    public get email(): string {
        return this._email;
    }

    public toJSON(): Record<string, unknown> {
        return {
            email: this._email
        };
    }

    public with(overrides: {email?: string}): ChangeEmailRequest {
        return new ChangeEmailRequest(
            'email' in overrides ? overrides.email! : this._email
        );
    }

    public static fromPlain(obj: {email: string}): ChangeEmailRequest {
        return new ChangeEmailRequest(
            obj.email
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangeEmailRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangeEmailRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangeEmailRequest'
    public baboonTypeIdentifier() {
        return ChangeEmailRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ChangeEmailRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ChangeEmailRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ChangeEmailRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ChangeEmailRequest_JsonCodec {
        return ChangeEmailRequest_JsonCodec.instance
    }
    public static binCodec(): ChangeEmailRequest_UEBACodec {
        return ChangeEmailRequest_UEBACodec.instance
    }
}

export class ChangeEmailRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ChangeEmailRequest): unknown {
        if (this !== ChangeEmailRequest_JsonCodec.lazyInstance.value) {
          return ChangeEmailRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "email": value.email,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ChangeEmailRequest {
        if (this !== ChangeEmailRequest_JsonCodec .lazyInstance.value) {
            return ChangeEmailRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ChangeEmailRequest (
            obj["email"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangeEmailRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangeEmailRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangeEmailRequest'
    public baboonTypeIdentifier() {
        return ChangeEmailRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChangeEmailRequest_JsonCodec())
    public static get instance(): ChangeEmailRequest_JsonCodec {
        return ChangeEmailRequest_JsonCodec.lazyInstance.value
    }
}

export class ChangeEmailRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ChangeEmailRequest, writer: BaboonBinWriter): void {
        if (this !== ChangeEmailRequest_UEBACodec.lazyInstance.value) {
            ChangeEmailRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.email);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.email);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ChangeEmailRequest {
        if (this !== ChangeEmailRequest_UEBACodec .lazyInstance.value) {
            return ChangeEmailRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const email = BinTools.readString(reader);
        return new ChangeEmailRequest(
            email,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangeEmailRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangeEmailRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangeEmailRequest'
    public baboonTypeIdentifier() {
        return ChangeEmailRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChangeEmailRequest_UEBACodec())
    public static get instance(): ChangeEmailRequest_UEBACodec {
        return ChangeEmailRequest_UEBACodec.lazyInstance.value
    }
}