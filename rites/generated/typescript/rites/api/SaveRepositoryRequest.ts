import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ForgeKind, ForgeKind_JsonCodec, ForgeKind_UEBACodec} from './ForgeKind.js'

export class SaveRepositoryRequest implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _forge: ForgeKind;
    private readonly _host: string;
    private readonly _project: string;
    private readonly _baseBranch: string;
    private readonly _credentialId: string;
    private readonly _expectedRevision: number;

    constructor(id: string, forge: ForgeKind, host: string, project: string, baseBranch: string, credentialId: string, expectedRevision: number) {
        this._id = id
        this._forge = forge
        this._host = host
        this._project = project
        this._baseBranch = baseBranch
        this._credentialId = credentialId
        this._expectedRevision = expectedRevision
    }

    public get id(): string {
        return this._id;
    }
    public get forge(): ForgeKind {
        return this._forge;
    }
    public get host(): string {
        return this._host;
    }
    public get project(): string {
        return this._project;
    }
    public get baseBranch(): string {
        return this._baseBranch;
    }
    public get credentialId(): string {
        return this._credentialId;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            forge: this._forge,
            host: this._host,
            project: this._project,
            baseBranch: this._baseBranch,
            credentialId: this._credentialId,
            expectedRevision: this._expectedRevision
        };
    }

    public with(overrides: {id?: string; forge?: ForgeKind; host?: string; project?: string; baseBranch?: string; credentialId?: string; expectedRevision?: number}): SaveRepositoryRequest {
        return new SaveRepositoryRequest(
            'id' in overrides ? overrides.id! : this._id,
            'forge' in overrides ? overrides.forge! : this._forge,
            'host' in overrides ? overrides.host! : this._host,
            'project' in overrides ? overrides.project! : this._project,
            'baseBranch' in overrides ? overrides.baseBranch! : this._baseBranch,
            'credentialId' in overrides ? overrides.credentialId! : this._credentialId,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision
        );
    }

    public static fromPlain(obj: {id: string; forge: ForgeKind; host: string; project: string; baseBranch: string; credentialId: string; expectedRevision: number}): SaveRepositoryRequest {
        return new SaveRepositoryRequest(
            obj.id,
            obj.forge,
            obj.host,
            obj.project,
            obj.baseBranch,
            obj.credentialId,
            obj.expectedRevision
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRepositoryRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRepositoryRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRepositoryRequest'
    public baboonTypeIdentifier() {
        return SaveRepositoryRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SaveRepositoryRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SaveRepositoryRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SaveRepositoryRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SaveRepositoryRequest_JsonCodec {
        return SaveRepositoryRequest_JsonCodec.instance
    }
    public static binCodec(): SaveRepositoryRequest_UEBACodec {
        return SaveRepositoryRequest_UEBACodec.instance
    }
}

export class SaveRepositoryRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SaveRepositoryRequest): unknown {
        if (this !== SaveRepositoryRequest_JsonCodec.lazyInstance.value) {
          return SaveRepositoryRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "forge": ForgeKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.forge),
            "host": value.host,
            "project": value.project,
            "baseBranch": value.baseBranch,
            "credentialId": value.credentialId,
            "expectedRevision": value.expectedRevision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SaveRepositoryRequest {
        if (this !== SaveRepositoryRequest_JsonCodec .lazyInstance.value) {
            return SaveRepositoryRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SaveRepositoryRequest (
            obj["id"] as string,
            ForgeKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["forge"]),
            obj["host"] as string,
            obj["project"] as string,
            obj["baseBranch"] as string,
            obj["credentialId"] as string,
            BaboonJsonDecode.i32(obj["expectedRevision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRepositoryRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRepositoryRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRepositoryRequest'
    public baboonTypeIdentifier() {
        return SaveRepositoryRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveRepositoryRequest_JsonCodec())
    public static get instance(): SaveRepositoryRequest_JsonCodec {
        return SaveRepositoryRequest_JsonCodec.lazyInstance.value
    }
}

export class SaveRepositoryRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SaveRepositoryRequest, writer: BaboonBinWriter): void {
        if (this !== SaveRepositoryRequest_UEBACodec.lazyInstance.value) {
            SaveRepositoryRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.project);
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
                BinTools.writeString(buffer, value.baseBranch);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.credentialId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.expectedRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            ForgeKind_UEBACodec.instance.encode(ctx, value.forge, writer);
            BinTools.writeString(writer, value.host);
            BinTools.writeString(writer, value.project);
            BinTools.writeString(writer, value.baseBranch);
            BinTools.writeUuid(writer, value.credentialId);
            BinTools.writeI32(writer, value.expectedRevision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SaveRepositoryRequest {
        if (this !== SaveRepositoryRequest_UEBACodec .lazyInstance.value) {
            return SaveRepositoryRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const forge = ForgeKind_UEBACodec.instance.decode(ctx, reader);
        const host = BinTools.readString(reader);
        const project = BinTools.readString(reader);
        const baseBranch = BinTools.readString(reader);
        const credentialId = BinTools.readUuid(reader);
        const expectedRevision = BinTools.readI32(reader);
        return new SaveRepositoryRequest(
            id,
            forge,
            host,
            project,
            baseBranch,
            credentialId,
            expectedRevision,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRepositoryRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRepositoryRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRepositoryRequest'
    public baboonTypeIdentifier() {
        return SaveRepositoryRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveRepositoryRequest_UEBACodec())
    public static get instance(): SaveRepositoryRequest_UEBACodec {
        return SaveRepositoryRequest_UEBACodec.lazyInstance.value
    }
}