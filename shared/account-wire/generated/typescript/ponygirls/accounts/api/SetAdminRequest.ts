import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SetAdminRequest implements BaboonGeneratedLatest {
    private readonly _admin: boolean;
    private readonly _currentPassword: string;

    constructor(admin: boolean, currentPassword: string) {
        this._admin = admin
        this._currentPassword = currentPassword
    }

    public get admin(): boolean {
        return this._admin;
    }
    public get currentPassword(): string {
        return this._currentPassword;
    }

    public toJSON(): Record<string, unknown> {
        return {
            admin: this._admin,
            currentPassword: this._currentPassword
        };
    }

    public with(overrides: {admin?: boolean; currentPassword?: string}): SetAdminRequest {
        return new SetAdminRequest(
            'admin' in overrides ? overrides.admin! : this._admin,
            'currentPassword' in overrides ? overrides.currentPassword! : this._currentPassword
        );
    }

    public static fromPlain(obj: {admin: boolean; currentPassword: string}): SetAdminRequest {
        return new SetAdminRequest(
            obj.admin,
            obj.currentPassword
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetAdminRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetAdminRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetAdminRequest'
    public baboonTypeIdentifier() {
        return SetAdminRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SetAdminRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SetAdminRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SetAdminRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SetAdminRequest_JsonCodec {
        return SetAdminRequest_JsonCodec.instance
    }
    public static binCodec(): SetAdminRequest_UEBACodec {
        return SetAdminRequest_UEBACodec.instance
    }
}

export class SetAdminRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SetAdminRequest): unknown {
        if (this !== SetAdminRequest_JsonCodec.lazyInstance.value) {
          return SetAdminRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "admin": value.admin,
            "currentPassword": value.currentPassword,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SetAdminRequest {
        if (this !== SetAdminRequest_JsonCodec .lazyInstance.value) {
            return SetAdminRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SetAdminRequest (
            obj["admin"] as boolean,
            obj["currentPassword"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetAdminRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetAdminRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetAdminRequest'
    public baboonTypeIdentifier() {
        return SetAdminRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetAdminRequest_JsonCodec())
    public static get instance(): SetAdminRequest_JsonCodec {
        return SetAdminRequest_JsonCodec.lazyInstance.value
    }
}

export class SetAdminRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SetAdminRequest, writer: BaboonBinWriter): void {
        if (this !== SetAdminRequest_UEBACodec.lazyInstance.value) {
            SetAdminRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.admin);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.admin);
            BinTools.writeString(writer, value.currentPassword);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SetAdminRequest {
        if (this !== SetAdminRequest_UEBACodec .lazyInstance.value) {
            return SetAdminRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const admin = BinTools.readBool(reader);
        const currentPassword = BinTools.readString(reader);
        return new SetAdminRequest(
            admin,
            currentPassword,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetAdminRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetAdminRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetAdminRequest'
    public baboonTypeIdentifier() {
        return SetAdminRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetAdminRequest_UEBACodec())
    public static get instance(): SetAdminRequest_UEBACodec {
        return SetAdminRequest_UEBACodec.lazyInstance.value
    }
}