import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SetOverrideRequest implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _override: string;
    private readonly _currentPassword: string;

    constructor(userId: string, override: string, currentPassword: string) {
        this._userId = userId
        this._override = override
        this._currentPassword = currentPassword
    }

    public get userId(): string {
        return this._userId;
    }
    public get override(): string {
        return this._override;
    }
    public get currentPassword(): string {
        return this._currentPassword;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            override: this._override,
            currentPassword: this._currentPassword
        };
    }

    public with(overrides: {userId?: string; override?: string; currentPassword?: string}): SetOverrideRequest {
        return new SetOverrideRequest(
            'userId' in overrides ? overrides.userId! : this._userId,
            'override' in overrides ? overrides.override! : this._override,
            'currentPassword' in overrides ? overrides.currentPassword! : this._currentPassword
        );
    }

    public static fromPlain(obj: {userId: string; override: string; currentPassword: string}): SetOverrideRequest {
        return new SetOverrideRequest(
            obj.userId,
            obj.override,
            obj.currentPassword
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetOverrideRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetOverrideRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetOverrideRequest'
    public baboonTypeIdentifier() {
        return SetOverrideRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SetOverrideRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SetOverrideRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SetOverrideRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SetOverrideRequest_JsonCodec {
        return SetOverrideRequest_JsonCodec.instance
    }
    public static binCodec(): SetOverrideRequest_UEBACodec {
        return SetOverrideRequest_UEBACodec.instance
    }
}

export class SetOverrideRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SetOverrideRequest): unknown {
        if (this !== SetOverrideRequest_JsonCodec.lazyInstance.value) {
          return SetOverrideRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "override": value.override,
            "currentPassword": value.currentPassword,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SetOverrideRequest {
        if (this !== SetOverrideRequest_JsonCodec .lazyInstance.value) {
            return SetOverrideRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SetOverrideRequest (
            obj["userId"] as string,
            obj["override"] as string,
            obj["currentPassword"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetOverrideRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetOverrideRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetOverrideRequest'
    public baboonTypeIdentifier() {
        return SetOverrideRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetOverrideRequest_JsonCodec())
    public static get instance(): SetOverrideRequest_JsonCodec {
        return SetOverrideRequest_JsonCodec.lazyInstance.value
    }
}

export class SetOverrideRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SetOverrideRequest, writer: BaboonBinWriter): void {
        if (this !== SetOverrideRequest_UEBACodec.lazyInstance.value) {
            SetOverrideRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userId);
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
                BinTools.writeString(buffer, value.override);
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
            BinTools.writeString(writer, value.userId);
            BinTools.writeString(writer, value.override);
            BinTools.writeString(writer, value.currentPassword);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SetOverrideRequest {
        if (this !== SetOverrideRequest_UEBACodec .lazyInstance.value) {
            return SetOverrideRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const override = BinTools.readString(reader);
        const currentPassword = BinTools.readString(reader);
        return new SetOverrideRequest(
            userId,
            override,
            currentPassword,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetOverrideRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetOverrideRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetOverrideRequest'
    public baboonTypeIdentifier() {
        return SetOverrideRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetOverrideRequest_UEBACodec())
    public static get instance(): SetOverrideRequest_UEBACodec {
        return SetOverrideRequest_UEBACodec.lazyInstance.value
    }
}