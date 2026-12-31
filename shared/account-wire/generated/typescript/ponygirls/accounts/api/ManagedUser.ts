import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {ManagedIdentity, ManagedIdentity_JsonCodec, ManagedIdentity_UEBACodec} from './ManagedIdentity.js'

export class ManagedUser implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _login: string | undefined;
    private readonly _displayName: string;
    private readonly _type: string;
    private readonly _source: string;
    private readonly _status: string;
    private readonly _admin: boolean;
    private readonly _email: string | undefined;
    private readonly _createdAt: string | undefined;
    private readonly _createdVia: string | undefined;
    private readonly _createdBy: string | undefined;
    private readonly _approvedBy: string | undefined;
    private readonly _totpRequired: boolean | undefined;
    private readonly _totpState: string;
    private readonly _locked: boolean;
    private readonly _pendingEnrollment: string | undefined;
    private readonly _identities: Array<ManagedIdentity> | undefined;
    private readonly _standing: string | undefined;
    private readonly _credentials: string | undefined;

    constructor(id: string, login: string | undefined, displayName: string, type_: string, source: string, status: string, admin: boolean, email: string | undefined, createdAt: string | undefined, createdVia: string | undefined, createdBy: string | undefined, approvedBy: string | undefined, totpRequired: boolean | undefined, totpState: string, locked: boolean, pendingEnrollment: string | undefined, identities: Array<ManagedIdentity> | undefined, standing: string | undefined, credentials: string | undefined) {
        this._id = id
        this._login = login
        this._displayName = displayName
        this._type = type_
        this._source = source
        this._status = status
        this._admin = admin
        this._email = email
        this._createdAt = createdAt
        this._createdVia = createdVia
        this._createdBy = createdBy
        this._approvedBy = approvedBy
        this._totpRequired = totpRequired
        this._totpState = totpState
        this._locked = locked
        this._pendingEnrollment = pendingEnrollment
        this._identities = identities
        this._standing = standing
        this._credentials = credentials
    }

    public get id(): string {
        return this._id;
    }
    public get login(): string | undefined {
        return this._login;
    }
    public get displayName(): string {
        return this._displayName;
    }
    public get type_(): string {
        return this._type;
    }
    public get source(): string {
        return this._source;
    }
    public get status(): string {
        return this._status;
    }
    public get admin(): boolean {
        return this._admin;
    }
    public get email(): string | undefined {
        return this._email;
    }
    public get createdAt(): string | undefined {
        return this._createdAt;
    }
    public get createdVia(): string | undefined {
        return this._createdVia;
    }
    public get createdBy(): string | undefined {
        return this._createdBy;
    }
    public get approvedBy(): string | undefined {
        return this._approvedBy;
    }
    public get totpRequired(): boolean | undefined {
        return this._totpRequired;
    }
    public get totpState(): string {
        return this._totpState;
    }
    public get locked(): boolean {
        return this._locked;
    }
    public get pendingEnrollment(): string | undefined {
        return this._pendingEnrollment;
    }
    public get identities(): Array<ManagedIdentity> | undefined {
        return this._identities;
    }
    public get standing(): string | undefined {
        return this._standing;
    }
    public get credentials(): string | undefined {
        return this._credentials;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            login: this._login !== undefined ? this._login : undefined,
            displayName: this._displayName,
            type: this._type,
            source: this._source,
            status: this._status,
            admin: this._admin,
            email: this._email !== undefined ? this._email : undefined,
            createdAt: this._createdAt !== undefined ? this._createdAt : undefined,
            createdVia: this._createdVia !== undefined ? this._createdVia : undefined,
            createdBy: this._createdBy !== undefined ? this._createdBy : undefined,
            approvedBy: this._approvedBy !== undefined ? this._approvedBy : undefined,
            totpRequired: this._totpRequired !== undefined ? this._totpRequired : undefined,
            totpState: this._totpState,
            locked: this._locked,
            pendingEnrollment: this._pendingEnrollment !== undefined ? this._pendingEnrollment : undefined,
            identities: this._identities !== undefined ? this._identities : undefined,
            standing: this._standing !== undefined ? this._standing : undefined,
            credentials: this._credentials !== undefined ? this._credentials : undefined
        };
    }

    public with(overrides: {id?: string; login?: string | undefined; displayName?: string; type?: string; source?: string; status?: string; admin?: boolean; email?: string | undefined; createdAt?: string | undefined; createdVia?: string | undefined; createdBy?: string | undefined; approvedBy?: string | undefined; totpRequired?: boolean | undefined; totpState?: string; locked?: boolean; pendingEnrollment?: string | undefined; identities?: Array<ManagedIdentity> | undefined; standing?: string | undefined; credentials?: string | undefined}): ManagedUser {
        return new ManagedUser(
            'id' in overrides ? overrides.id! : this._id,
            'login' in overrides ? overrides.login! : this._login,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'type' in overrides ? overrides.type! : this._type,
            'source' in overrides ? overrides.source! : this._source,
            'status' in overrides ? overrides.status! : this._status,
            'admin' in overrides ? overrides.admin! : this._admin,
            'email' in overrides ? overrides.email! : this._email,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'createdVia' in overrides ? overrides.createdVia! : this._createdVia,
            'createdBy' in overrides ? overrides.createdBy! : this._createdBy,
            'approvedBy' in overrides ? overrides.approvedBy! : this._approvedBy,
            'totpRequired' in overrides ? overrides.totpRequired! : this._totpRequired,
            'totpState' in overrides ? overrides.totpState! : this._totpState,
            'locked' in overrides ? overrides.locked! : this._locked,
            'pendingEnrollment' in overrides ? overrides.pendingEnrollment! : this._pendingEnrollment,
            'identities' in overrides ? overrides.identities! : this._identities,
            'standing' in overrides ? overrides.standing! : this._standing,
            'credentials' in overrides ? overrides.credentials! : this._credentials
        );
    }

    public static fromPlain(obj: {id: string; login: string | undefined; displayName: string; type: string; source: string; status: string; admin: boolean; email: string | undefined; createdAt: string | undefined; createdVia: string | undefined; createdBy: string | undefined; approvedBy: string | undefined; totpRequired: boolean | undefined; totpState: string; locked: boolean; pendingEnrollment: string | undefined; identities: Array<ManagedIdentity> | undefined; standing: string | undefined; credentials: string | undefined}): ManagedUser {
        return new ManagedUser(
            obj.id,
            obj.login,
            obj.displayName,
            obj.type,
            obj.source,
            obj.status,
            obj.admin,
            obj.email,
            obj.createdAt,
            obj.createdVia,
            obj.createdBy,
            obj.approvedBy,
            obj.totpRequired,
            obj.totpState,
            obj.locked,
            obj.pendingEnrollment,
            obj.identities,
            obj.standing,
            obj.credentials
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUser.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUser.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUser'
    public baboonTypeIdentifier() {
        return ManagedUser.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManagedUser.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManagedUser.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManagedUser.BaboonMinReaderVersions
    }
    public static jsonCodec(): ManagedUser_JsonCodec {
        return ManagedUser_JsonCodec.instance
    }
    public static binCodec(): ManagedUser_UEBACodec {
        return ManagedUser_UEBACodec.instance
    }
}

export class ManagedUser_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManagedUser): unknown {
        if (this !== ManagedUser_JsonCodec.lazyInstance.value) {
          return ManagedUser_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "login": value.login === undefined ? null : value.login,
            "displayName": value.displayName,
            "type": value.type_,
            "source": value.source,
            "status": value.status,
            "admin": value.admin,
            "email": value.email === undefined ? null : value.email,
            "createdAt": value.createdAt === undefined ? null : value.createdAt,
            "createdVia": value.createdVia === undefined ? null : value.createdVia,
            "createdBy": value.createdBy === undefined ? null : value.createdBy,
            "approvedBy": value.approvedBy === undefined ? null : value.approvedBy,
            "totpRequired": value.totpRequired === undefined ? null : value.totpRequired,
            "totpState": value.totpState,
            "locked": value.locked,
            "pendingEnrollment": value.pendingEnrollment === undefined ? null : value.pendingEnrollment,
            "identities": value.identities === undefined ? null : Array.from(value.identities).map(item => ManagedIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "standing": value.standing === undefined ? null : value.standing,
            "credentials": value.credentials === undefined ? null : value.credentials,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManagedUser {
        if (this !== ManagedUser_JsonCodec .lazyInstance.value) {
            return ManagedUser_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManagedUser (
            obj["id"] as string,
            obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] as string,
            obj["displayName"] as string,
            obj["type"] as string,
            obj["source"] as string,
            obj["status"] as string,
            obj["admin"] as boolean,
            obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] as string,
            obj["createdAt"] === undefined || obj["createdAt"] === null ? undefined : obj["createdAt"] === undefined || obj["createdAt"] === null ? undefined : obj["createdAt"] as string,
            obj["createdVia"] === undefined || obj["createdVia"] === null ? undefined : obj["createdVia"] === undefined || obj["createdVia"] === null ? undefined : obj["createdVia"] as string,
            obj["createdBy"] === undefined || obj["createdBy"] === null ? undefined : obj["createdBy"] === undefined || obj["createdBy"] === null ? undefined : obj["createdBy"] as string,
            obj["approvedBy"] === undefined || obj["approvedBy"] === null ? undefined : obj["approvedBy"] === undefined || obj["approvedBy"] === null ? undefined : obj["approvedBy"] as string,
            obj["totpRequired"] === undefined || obj["totpRequired"] === null ? undefined : obj["totpRequired"] === undefined || obj["totpRequired"] === null ? undefined : obj["totpRequired"] as boolean,
            obj["totpState"] as string,
            obj["locked"] as boolean,
            obj["pendingEnrollment"] === undefined || obj["pendingEnrollment"] === null ? undefined : obj["pendingEnrollment"] === undefined || obj["pendingEnrollment"] === null ? undefined : obj["pendingEnrollment"] as string,
            obj["identities"] === undefined || obj["identities"] === null ? undefined : obj["identities"] === undefined || obj["identities"] === null ? undefined : (obj["identities"] as unknown[]).map(item => ManagedIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["standing"] === undefined || obj["standing"] === null ? undefined : obj["standing"] === undefined || obj["standing"] === null ? undefined : obj["standing"] as string,
            obj["credentials"] === undefined || obj["credentials"] === null ? undefined : obj["credentials"] === undefined || obj["credentials"] === null ? undefined : obj["credentials"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUser_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUser_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUser'
    public baboonTypeIdentifier() {
        return ManagedUser_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedUser_JsonCodec())
    public static get instance(): ManagedUser_JsonCodec {
        return ManagedUser_JsonCodec.lazyInstance.value
    }
}

export class ManagedUser_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManagedUser, writer: BaboonBinWriter): void {
        if (this !== ManagedUser_UEBACodec.lazyInstance.value) {
            ManagedUser_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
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
                if (value.login === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.login);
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
                BinTools.writeString(buffer, value.displayName);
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
                BinTools.writeString(buffer, value.type_);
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
                BinTools.writeString(buffer, value.source);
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
                BinTools.writeString(buffer, value.status);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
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
                if (value.email === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.email);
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
                if (value.createdAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.createdAt);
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
                if (value.createdVia === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.createdVia);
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
                if (value.createdBy === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.createdBy);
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
                if (value.approvedBy === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.approvedBy);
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
                if (value.totpRequired === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.totpRequired);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.totpState);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.locked);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.pendingEnrollment === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.pendingEnrollment);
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
                if (value.identities === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.identities).length);
                for (const item of value.identities) {
                    ManagedIdentity_UEBACodec.instance.encode(ctx, item, buffer);
                }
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
                if (value.standing === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.standing);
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
                if (value.credentials === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.credentials);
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
            BinTools.writeString(writer, value.id);
            if (value.login === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.login);
            }
            BinTools.writeString(writer, value.displayName);
            BinTools.writeString(writer, value.type_);
            BinTools.writeString(writer, value.source);
            BinTools.writeString(writer, value.status);
            BinTools.writeBool(writer, value.admin);
            if (value.email === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.email);
            }
            if (value.createdAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.createdAt);
            }
            if (value.createdVia === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.createdVia);
            }
            if (value.createdBy === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.createdBy);
            }
            if (value.approvedBy === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.approvedBy);
            }
            if (value.totpRequired === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.totpRequired);
            }
            BinTools.writeString(writer, value.totpState);
            BinTools.writeBool(writer, value.locked);
            if (value.pendingEnrollment === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.pendingEnrollment);
            }
            if (value.identities === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.identities).length);
                for (const item of value.identities) {
                    ManagedIdentity_UEBACodec.instance.encode(ctx, item, writer);
                }
            }
            if (value.standing === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.standing);
            }
            if (value.credentials === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.credentials);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManagedUser {
        if (this !== ManagedUser_UEBACodec .lazyInstance.value) {
            return ManagedUser_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 17);
        if (ctx.useIndices && indexCount !== 17) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const login = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const displayName = BinTools.readString(reader);
        const type_ = BinTools.readString(reader);
        const source = BinTools.readString(reader);
        const status = BinTools.readString(reader);
        const admin = BinTools.readBool(reader);
        const email = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const createdAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const createdVia = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const createdBy = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const approvedBy = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const totpRequired = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const totpState = BinTools.readString(reader);
        const locked = BinTools.readBool(reader);
        const pendingEnrollment = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const identities = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => ManagedIdentity_UEBACodec.instance.decode(ctx, reader)));
        const standing = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const credentials = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ManagedUser(
            id,
            login,
            displayName,
            type_,
            source,
            status,
            admin,
            email,
            createdAt,
            createdVia,
            createdBy,
            approvedBy,
            totpRequired,
            totpState,
            locked,
            pendingEnrollment,
            identities,
            standing,
            credentials,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUser_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUser_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUser'
    public baboonTypeIdentifier() {
        return ManagedUser_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedUser_UEBACodec())
    public static get instance(): ManagedUser_UEBACodec {
        return ManagedUser_UEBACodec.lazyInstance.value
    }
}