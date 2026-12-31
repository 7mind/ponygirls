import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CredentialMode, CredentialMode_JsonCodec, CredentialMode_UEBACodec} from './CredentialMode.js'
import {ForgeKind, ForgeKind_JsonCodec, ForgeKind_UEBACodec} from './ForgeKind.js'

export class SaveCredentialRequest implements BaboonGeneratedLatest {
    private readonly _id: string | undefined;
    private readonly _name: string;
    private readonly _forge: ForgeKind;
    private readonly _host: string;
    private readonly _secret: string;
    private readonly _expectedRevision: number;
    private readonly _mode: CredentialMode;
    private readonly _oauthClientId: string | undefined;
    private readonly _refreshToken: string | undefined;
    private readonly _expiresAt: string | undefined;

    constructor(id: string | undefined, name: string, forge: ForgeKind, host: string, secret: string, expectedRevision: number, mode: CredentialMode, oauthClientId: string | undefined, refreshToken: string | undefined, expiresAt: string | undefined) {
        this._id = id
        this._name = name
        this._forge = forge
        this._host = host
        this._secret = secret
        this._expectedRevision = expectedRevision
        this._mode = mode
        this._oauthClientId = oauthClientId
        this._refreshToken = refreshToken
        this._expiresAt = expiresAt
    }

    public get id(): string | undefined {
        return this._id;
    }
    public get name(): string {
        return this._name;
    }
    public get forge(): ForgeKind {
        return this._forge;
    }
    public get host(): string {
        return this._host;
    }
    public get secret(): string {
        return this._secret;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }
    public get mode(): CredentialMode {
        return this._mode;
    }
    public get oauthClientId(): string | undefined {
        return this._oauthClientId;
    }
    public get refreshToken(): string | undefined {
        return this._refreshToken;
    }
    public get expiresAt(): string | undefined {
        return this._expiresAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id !== undefined ? this._id : undefined,
            name: this._name,
            forge: this._forge,
            host: this._host,
            secret: this._secret,
            expectedRevision: this._expectedRevision,
            mode: this._mode,
            oauthClientId: this._oauthClientId !== undefined ? this._oauthClientId : undefined,
            refreshToken: this._refreshToken !== undefined ? this._refreshToken : undefined,
            expiresAt: this._expiresAt !== undefined ? this._expiresAt : undefined
        };
    }

    public with(overrides: {id?: string | undefined; name?: string; forge?: ForgeKind; host?: string; secret?: string; expectedRevision?: number; mode?: CredentialMode; oauthClientId?: string | undefined; refreshToken?: string | undefined; expiresAt?: string | undefined}): SaveCredentialRequest {
        return new SaveCredentialRequest(
            'id' in overrides ? overrides.id! : this._id,
            'name' in overrides ? overrides.name! : this._name,
            'forge' in overrides ? overrides.forge! : this._forge,
            'host' in overrides ? overrides.host! : this._host,
            'secret' in overrides ? overrides.secret! : this._secret,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision,
            'mode' in overrides ? overrides.mode! : this._mode,
            'oauthClientId' in overrides ? overrides.oauthClientId! : this._oauthClientId,
            'refreshToken' in overrides ? overrides.refreshToken! : this._refreshToken,
            'expiresAt' in overrides ? overrides.expiresAt! : this._expiresAt
        );
    }

    public static fromPlain(obj: {id: string | undefined; name: string; forge: ForgeKind; host: string; secret: string; expectedRevision: number; mode: CredentialMode; oauthClientId: string | undefined; refreshToken: string | undefined; expiresAt: string | undefined}): SaveCredentialRequest {
        return new SaveCredentialRequest(
            obj.id,
            obj.name,
            obj.forge,
            obj.host,
            obj.secret,
            obj.expectedRevision,
            obj.mode,
            obj.oauthClientId,
            obj.refreshToken,
            obj.expiresAt
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveCredentialRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveCredentialRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveCredentialRequest'
    public baboonTypeIdentifier() {
        return SaveCredentialRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SaveCredentialRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SaveCredentialRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SaveCredentialRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SaveCredentialRequest_JsonCodec {
        return SaveCredentialRequest_JsonCodec.instance
    }
    public static binCodec(): SaveCredentialRequest_UEBACodec {
        return SaveCredentialRequest_UEBACodec.instance
    }
}

export class SaveCredentialRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SaveCredentialRequest): unknown {
        if (this !== SaveCredentialRequest_JsonCodec.lazyInstance.value) {
          return SaveCredentialRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id === undefined ? null : value.id,
            "name": value.name,
            "forge": ForgeKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.forge),
            "host": value.host,
            "secret": value.secret,
            "expectedRevision": value.expectedRevision,
            "mode": CredentialMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "oauthClientId": value.oauthClientId === undefined ? null : value.oauthClientId,
            "refreshToken": value.refreshToken === undefined ? null : value.refreshToken,
            "expiresAt": value.expiresAt === undefined ? null : value.expiresAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SaveCredentialRequest {
        if (this !== SaveCredentialRequest_JsonCodec .lazyInstance.value) {
            return SaveCredentialRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SaveCredentialRequest (
            obj["id"] === undefined || obj["id"] === null ? undefined : obj["id"] === undefined || obj["id"] === null ? undefined : obj["id"] as string,
            obj["name"] as string,
            ForgeKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["forge"]),
            obj["host"] as string,
            obj["secret"] as string,
            BaboonJsonDecode.i32(obj["expectedRevision"]),
            CredentialMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["oauthClientId"] === undefined || obj["oauthClientId"] === null ? undefined : obj["oauthClientId"] === undefined || obj["oauthClientId"] === null ? undefined : obj["oauthClientId"] as string,
            obj["refreshToken"] === undefined || obj["refreshToken"] === null ? undefined : obj["refreshToken"] === undefined || obj["refreshToken"] === null ? undefined : obj["refreshToken"] as string,
            obj["expiresAt"] === undefined || obj["expiresAt"] === null ? undefined : obj["expiresAt"] === undefined || obj["expiresAt"] === null ? undefined : obj["expiresAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveCredentialRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveCredentialRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveCredentialRequest'
    public baboonTypeIdentifier() {
        return SaveCredentialRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveCredentialRequest_JsonCodec())
    public static get instance(): SaveCredentialRequest_JsonCodec {
        return SaveCredentialRequest_JsonCodec.lazyInstance.value
    }
}

export class SaveCredentialRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SaveCredentialRequest, writer: BaboonBinWriter): void {
        if (this !== SaveCredentialRequest_UEBACodec.lazyInstance.value) {
            SaveCredentialRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.id === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeUuid(buffer, value.id);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([17, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ForgeKind_UEBACodec.instance.encode(ctx, value.forge, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.host);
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
                BinTools.writeString(buffer, value.secret);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.expectedRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                CredentialMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.oauthClientId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.oauthClientId);
            }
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
                if (value.refreshToken === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.refreshToken);
            }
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
                if (value.expiresAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.expiresAt);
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
            if (value.id === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeUuid(writer, value.id);
            }
            BinTools.writeString(writer, value.name);
            ForgeKind_UEBACodec.instance.encode(ctx, value.forge, writer);
            BinTools.writeString(writer, value.host);
            BinTools.writeString(writer, value.secret);
            BinTools.writeI32(writer, value.expectedRevision);
            CredentialMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            if (value.oauthClientId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.oauthClientId);
            }
            if (value.refreshToken === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.refreshToken);
            }
            if (value.expiresAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.expiresAt);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SaveCredentialRequest {
        if (this !== SaveCredentialRequest_UEBACodec .lazyInstance.value) {
            return SaveCredentialRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = (!BinTools.readBool(reader) ? undefined : BinTools.readUuid(reader));
        const name = BinTools.readString(reader);
        const forge = ForgeKind_UEBACodec.instance.decode(ctx, reader);
        const host = BinTools.readString(reader);
        const secret = BinTools.readString(reader);
        const expectedRevision = BinTools.readI32(reader);
        const mode = CredentialMode_UEBACodec.instance.decode(ctx, reader);
        const oauthClientId = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const refreshToken = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const expiresAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SaveCredentialRequest(
            id,
            name,
            forge,
            host,
            secret,
            expectedRevision,
            mode,
            oauthClientId,
            refreshToken,
            expiresAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveCredentialRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveCredentialRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveCredentialRequest'
    public baboonTypeIdentifier() {
        return SaveCredentialRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveCredentialRequest_UEBACodec())
    public static get instance(): SaveCredentialRequest_UEBACodec {
        return SaveCredentialRequest_UEBACodec.lazyInstance.value
    }
}