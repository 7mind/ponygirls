import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class ChangePasswordRequest implements BaboonGeneratedLatest {
    private readonly _currentPassword: string;
    private readonly _newPassword: string;

    constructor(currentPassword: string, newPassword: string) {
        this._currentPassword = currentPassword
        this._newPassword = newPassword
    }

    public get currentPassword(): string {
        return this._currentPassword;
    }
    public get newPassword(): string {
        return this._newPassword;
    }

    public toJSON(): Record<string, unknown> {
        return {
            currentPassword: this._currentPassword,
            newPassword: this._newPassword
        };
    }

    public with(overrides: {currentPassword?: string; newPassword?: string}): ChangePasswordRequest {
        return new ChangePasswordRequest(
            'currentPassword' in overrides ? overrides.currentPassword! : this._currentPassword,
            'newPassword' in overrides ? overrides.newPassword! : this._newPassword
        );
    }

    public static fromPlain(obj: {currentPassword: string; newPassword: string}): ChangePasswordRequest {
        return new ChangePasswordRequest(
            obj.currentPassword,
            obj.newPassword
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangePasswordRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangePasswordRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangePasswordRequest'
    public baboonTypeIdentifier() {
        return ChangePasswordRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ChangePasswordRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ChangePasswordRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ChangePasswordRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ChangePasswordRequest_JsonCodec {
        return ChangePasswordRequest_JsonCodec.instance
    }
    public static binCodec(): ChangePasswordRequest_UEBACodec {
        return ChangePasswordRequest_UEBACodec.instance
    }
}

export class ChangePasswordRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ChangePasswordRequest): unknown {
        if (this !== ChangePasswordRequest_JsonCodec.lazyInstance.value) {
          return ChangePasswordRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "currentPassword": value.currentPassword,
            "newPassword": value.newPassword,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ChangePasswordRequest {
        if (this !== ChangePasswordRequest_JsonCodec .lazyInstance.value) {
            return ChangePasswordRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ChangePasswordRequest (
            obj["currentPassword"] as string,
            obj["newPassword"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangePasswordRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangePasswordRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangePasswordRequest'
    public baboonTypeIdentifier() {
        return ChangePasswordRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChangePasswordRequest_JsonCodec())
    public static get instance(): ChangePasswordRequest_JsonCodec {
        return ChangePasswordRequest_JsonCodec.lazyInstance.value
    }
}

export class ChangePasswordRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ChangePasswordRequest, writer: BaboonBinWriter): void {
        if (this !== ChangePasswordRequest_UEBACodec.lazyInstance.value) {
            ChangePasswordRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.currentPassword);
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
                BinTools.writeString(buffer, value.newPassword);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.currentPassword);
            BinTools.writeString(writer, value.newPassword);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ChangePasswordRequest {
        if (this !== ChangePasswordRequest_UEBACodec .lazyInstance.value) {
            return ChangePasswordRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const currentPassword = BinTools.readString(reader);
        const newPassword = BinTools.readString(reader);
        return new ChangePasswordRequest(
            currentPassword,
            newPassword,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChangePasswordRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ChangePasswordRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ChangePasswordRequest'
    public baboonTypeIdentifier() {
        return ChangePasswordRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChangePasswordRequest_UEBACodec())
    public static get instance(): ChangePasswordRequest_UEBACodec {
        return ChangePasswordRequest_UEBACodec.lazyInstance.value
    }
}