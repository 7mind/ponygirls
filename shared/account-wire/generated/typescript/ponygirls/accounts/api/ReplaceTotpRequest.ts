import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class ReplaceTotpRequest implements BaboonGeneratedLatest {
    private readonly _currentPassword: string;
    private readonly _totpSecret: string;
    private readonly _totpCode: string;
    private readonly _currentTotp: string | undefined;

    constructor(currentPassword: string, totpSecret: string, totpCode: string, currentTotp: string | undefined) {
        this._currentPassword = currentPassword
        this._totpSecret = totpSecret
        this._totpCode = totpCode
        this._currentTotp = currentTotp
    }

    public get currentPassword(): string {
        return this._currentPassword;
    }
    public get totpSecret(): string {
        return this._totpSecret;
    }
    public get totpCode(): string {
        return this._totpCode;
    }
    public get currentTotp(): string | undefined {
        return this._currentTotp;
    }

    public toJSON(): Record<string, unknown> {
        return {
            currentPassword: this._currentPassword,
            totpSecret: this._totpSecret,
            totpCode: this._totpCode,
            currentTotp: this._currentTotp !== undefined ? this._currentTotp : undefined
        };
    }

    public with(overrides: {currentPassword?: string; totpSecret?: string; totpCode?: string; currentTotp?: string | undefined}): ReplaceTotpRequest {
        return new ReplaceTotpRequest(
            'currentPassword' in overrides ? overrides.currentPassword! : this._currentPassword,
            'totpSecret' in overrides ? overrides.totpSecret! : this._totpSecret,
            'totpCode' in overrides ? overrides.totpCode! : this._totpCode,
            'currentTotp' in overrides ? overrides.currentTotp! : this._currentTotp
        );
    }

    public static fromPlain(obj: {currentPassword: string; totpSecret: string; totpCode: string; currentTotp: string | undefined}): ReplaceTotpRequest {
        return new ReplaceTotpRequest(
            obj.currentPassword,
            obj.totpSecret,
            obj.totpCode,
            obj.currentTotp
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ReplaceTotpRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ReplaceTotpRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ReplaceTotpRequest'
    public baboonTypeIdentifier() {
        return ReplaceTotpRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ReplaceTotpRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ReplaceTotpRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ReplaceTotpRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReplaceTotpRequest_JsonCodec {
        return ReplaceTotpRequest_JsonCodec.instance
    }
    public static binCodec(): ReplaceTotpRequest_UEBACodec {
        return ReplaceTotpRequest_UEBACodec.instance
    }
}

export class ReplaceTotpRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReplaceTotpRequest): unknown {
        if (this !== ReplaceTotpRequest_JsonCodec.lazyInstance.value) {
          return ReplaceTotpRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "currentPassword": value.currentPassword,
            "totpSecret": value.totpSecret,
            "totpCode": value.totpCode,
            "currentTotp": value.currentTotp === undefined ? null : value.currentTotp,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReplaceTotpRequest {
        if (this !== ReplaceTotpRequest_JsonCodec .lazyInstance.value) {
            return ReplaceTotpRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReplaceTotpRequest (
            obj["currentPassword"] as string,
            obj["totpSecret"] as string,
            obj["totpCode"] as string,
            obj["currentTotp"] === undefined || obj["currentTotp"] === null ? undefined : obj["currentTotp"] === undefined || obj["currentTotp"] === null ? undefined : obj["currentTotp"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ReplaceTotpRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ReplaceTotpRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ReplaceTotpRequest'
    public baboonTypeIdentifier() {
        return ReplaceTotpRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReplaceTotpRequest_JsonCodec())
    public static get instance(): ReplaceTotpRequest_JsonCodec {
        return ReplaceTotpRequest_JsonCodec.lazyInstance.value
    }
}

export class ReplaceTotpRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReplaceTotpRequest, writer: BaboonBinWriter): void {
        if (this !== ReplaceTotpRequest_UEBACodec.lazyInstance.value) {
            ReplaceTotpRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.totpSecret);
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
                BinTools.writeString(buffer, value.totpCode);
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
                if (value.currentTotp === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.currentTotp);
            }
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
            BinTools.writeString(writer, value.totpSecret);
            BinTools.writeString(writer, value.totpCode);
            if (value.currentTotp === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.currentTotp);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReplaceTotpRequest {
        if (this !== ReplaceTotpRequest_UEBACodec .lazyInstance.value) {
            return ReplaceTotpRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const currentPassword = BinTools.readString(reader);
        const totpSecret = BinTools.readString(reader);
        const totpCode = BinTools.readString(reader);
        const currentTotp = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ReplaceTotpRequest(
            currentPassword,
            totpSecret,
            totpCode,
            currentTotp,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ReplaceTotpRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ReplaceTotpRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ReplaceTotpRequest'
    public baboonTypeIdentifier() {
        return ReplaceTotpRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReplaceTotpRequest_UEBACodec())
    public static get instance(): ReplaceTotpRequest_UEBACodec {
        return ReplaceTotpRequest_UEBACodec.lazyInstance.value
    }
}