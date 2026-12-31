import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Enrollment implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _username: string;
    private readonly _kind: string;
    private readonly _createdBy: string;
    private readonly _createdAt: string;
    private readonly _expiresAt: string;

    constructor(id: string, username: string, kind: string, createdBy: string, createdAt: string, expiresAt: string) {
        this._id = id
        this._username = username
        this._kind = kind
        this._createdBy = createdBy
        this._createdAt = createdAt
        this._expiresAt = expiresAt
    }

    public get id(): string {
        return this._id;
    }
    public get username(): string {
        return this._username;
    }
    public get kind(): string {
        return this._kind;
    }
    public get createdBy(): string {
        return this._createdBy;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get expiresAt(): string {
        return this._expiresAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            username: this._username,
            kind: this._kind,
            createdBy: this._createdBy,
            createdAt: this._createdAt,
            expiresAt: this._expiresAt
        };
    }

    public with(overrides: {id?: string; username?: string; kind?: string; createdBy?: string; createdAt?: string; expiresAt?: string}): Enrollment {
        return new Enrollment(
            'id' in overrides ? overrides.id! : this._id,
            'username' in overrides ? overrides.username! : this._username,
            'kind' in overrides ? overrides.kind! : this._kind,
            'createdBy' in overrides ? overrides.createdBy! : this._createdBy,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'expiresAt' in overrides ? overrides.expiresAt! : this._expiresAt
        );
    }

    public static fromPlain(obj: {id: string; username: string; kind: string; createdBy: string; createdAt: string; expiresAt: string}): Enrollment {
        return new Enrollment(
            obj.id,
            obj.username,
            obj.kind,
            obj.createdBy,
            obj.createdAt,
            obj.expiresAt
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Enrollment.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Enrollment.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Enrollment'
    public baboonTypeIdentifier() {
        return Enrollment.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Enrollment.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Enrollment.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Enrollment.BaboonMinReaderVersions
    }
    public static jsonCodec(): Enrollment_JsonCodec {
        return Enrollment_JsonCodec.instance
    }
    public static binCodec(): Enrollment_UEBACodec {
        return Enrollment_UEBACodec.instance
    }
}

export class Enrollment_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Enrollment): unknown {
        if (this !== Enrollment_JsonCodec.lazyInstance.value) {
          return Enrollment_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "username": value.username,
            "kind": value.kind,
            "createdBy": value.createdBy,
            "createdAt": value.createdAt,
            "expiresAt": value.expiresAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Enrollment {
        if (this !== Enrollment_JsonCodec .lazyInstance.value) {
            return Enrollment_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Enrollment (
            obj["id"] as string,
            obj["username"] as string,
            obj["kind"] as string,
            obj["createdBy"] as string,
            obj["createdAt"] as string,
            obj["expiresAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Enrollment_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Enrollment_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Enrollment'
    public baboonTypeIdentifier() {
        return Enrollment_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Enrollment_JsonCodec())
    public static get instance(): Enrollment_JsonCodec {
        return Enrollment_JsonCodec.lazyInstance.value
    }
}

export class Enrollment_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Enrollment, writer: BaboonBinWriter): void {
        if (this !== Enrollment_UEBACodec.lazyInstance.value) {
            Enrollment_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.username);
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
                BinTools.writeString(buffer, value.kind);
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
                BinTools.writeString(buffer, value.createdBy);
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
                BinTools.writeString(buffer, value.createdAt);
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
                BinTools.writeString(buffer, value.expiresAt);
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
            BinTools.writeString(writer, value.username);
            BinTools.writeString(writer, value.kind);
            BinTools.writeString(writer, value.createdBy);
            BinTools.writeString(writer, value.createdAt);
            BinTools.writeString(writer, value.expiresAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Enrollment {
        if (this !== Enrollment_UEBACodec .lazyInstance.value) {
            return Enrollment_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const username = BinTools.readString(reader);
        const kind = BinTools.readString(reader);
        const createdBy = BinTools.readString(reader);
        const createdAt = BinTools.readString(reader);
        const expiresAt = BinTools.readString(reader);
        return new Enrollment(
            id,
            username,
            kind,
            createdBy,
            createdAt,
            expiresAt,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Enrollment_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Enrollment_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Enrollment'
    public baboonTypeIdentifier() {
        return Enrollment_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Enrollment_UEBACodec())
    public static get instance(): Enrollment_UEBACodec {
        return Enrollment_UEBACodec.lazyInstance.value
    }
}