import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Metadata implements BaboonGeneratedLatest {
    private readonly _title: string;
    private readonly _project: string | undefined;
    private readonly _workdir: string | undefined;
    private readonly _gitRemote: string | undefined;
    private readonly _gitBranch: string | undefined;
    private readonly _gitCommit: string | undefined;
    private readonly _producer: string;
    private readonly _model: string | undefined;
    private readonly _startedAt: string | undefined;
    private readonly _endedAt: string | undefined;
    private readonly _tags: Array<string>;

    constructor(title: string, project: string | undefined, workdir: string | undefined, gitRemote: string | undefined, gitBranch: string | undefined, gitCommit: string | undefined, producer: string, model: string | undefined, startedAt: string | undefined, endedAt: string | undefined, tags: Array<string>) {
        this._title = title
        this._project = project
        this._workdir = workdir
        this._gitRemote = gitRemote
        this._gitBranch = gitBranch
        this._gitCommit = gitCommit
        this._producer = producer
        this._model = model
        this._startedAt = startedAt
        this._endedAt = endedAt
        this._tags = tags
    }

    public get title(): string {
        return this._title;
    }
    public get project(): string | undefined {
        return this._project;
    }
    public get workdir(): string | undefined {
        return this._workdir;
    }
    public get gitRemote(): string | undefined {
        return this._gitRemote;
    }
    public get gitBranch(): string | undefined {
        return this._gitBranch;
    }
    public get gitCommit(): string | undefined {
        return this._gitCommit;
    }
    public get producer(): string {
        return this._producer;
    }
    public get model(): string | undefined {
        return this._model;
    }
    public get startedAt(): string | undefined {
        return this._startedAt;
    }
    public get endedAt(): string | undefined {
        return this._endedAt;
    }
    public get tags(): Array<string> {
        return this._tags;
    }

    public toJSON(): Record<string, unknown> {
        return {
            title: this._title,
            project: this._project !== undefined ? this._project : undefined,
            workdir: this._workdir !== undefined ? this._workdir : undefined,
            gitRemote: this._gitRemote !== undefined ? this._gitRemote : undefined,
            gitBranch: this._gitBranch !== undefined ? this._gitBranch : undefined,
            gitCommit: this._gitCommit !== undefined ? this._gitCommit : undefined,
            producer: this._producer,
            model: this._model !== undefined ? this._model : undefined,
            startedAt: this._startedAt !== undefined ? this._startedAt : undefined,
            endedAt: this._endedAt !== undefined ? this._endedAt : undefined,
            tags: this._tags
        };
    }

    public with(overrides: {title?: string; project?: string | undefined; workdir?: string | undefined; gitRemote?: string | undefined; gitBranch?: string | undefined; gitCommit?: string | undefined; producer?: string; model?: string | undefined; startedAt?: string | undefined; endedAt?: string | undefined; tags?: Array<string>}): Metadata {
        return new Metadata(
            'title' in overrides ? overrides.title! : this._title,
            'project' in overrides ? overrides.project! : this._project,
            'workdir' in overrides ? overrides.workdir! : this._workdir,
            'gitRemote' in overrides ? overrides.gitRemote! : this._gitRemote,
            'gitBranch' in overrides ? overrides.gitBranch! : this._gitBranch,
            'gitCommit' in overrides ? overrides.gitCommit! : this._gitCommit,
            'producer' in overrides ? overrides.producer! : this._producer,
            'model' in overrides ? overrides.model! : this._model,
            'startedAt' in overrides ? overrides.startedAt! : this._startedAt,
            'endedAt' in overrides ? overrides.endedAt! : this._endedAt,
            'tags' in overrides ? overrides.tags! : this._tags
        );
    }

    public static fromPlain(obj: {title: string; project: string | undefined; workdir: string | undefined; gitRemote: string | undefined; gitBranch: string | undefined; gitCommit: string | undefined; producer: string; model: string | undefined; startedAt: string | undefined; endedAt: string | undefined; tags: Array<string>}): Metadata {
        return new Metadata(
            obj.title,
            obj.project,
            obj.workdir,
            obj.gitRemote,
            obj.gitBranch,
            obj.gitCommit,
            obj.producer,
            obj.model,
            obj.startedAt,
            obj.endedAt,
            obj.tags
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Metadata.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Metadata.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Metadata'
    public baboonTypeIdentifier() {
        return Metadata.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Metadata.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Metadata.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Metadata.BaboonMinReaderVersions
    }
    public static jsonCodec(): Metadata_JsonCodec {
        return Metadata_JsonCodec.instance
    }
    public static binCodec(): Metadata_UEBACodec {
        return Metadata_UEBACodec.instance
    }
}

export class Metadata_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Metadata): unknown {
        if (this !== Metadata_JsonCodec.lazyInstance.value) {
          return Metadata_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "title": value.title,
            "project": value.project === undefined ? null : value.project,
            "workdir": value.workdir === undefined ? null : value.workdir,
            "gitRemote": value.gitRemote === undefined ? null : value.gitRemote,
            "gitBranch": value.gitBranch === undefined ? null : value.gitBranch,
            "gitCommit": value.gitCommit === undefined ? null : value.gitCommit,
            "producer": value.producer,
            "model": value.model === undefined ? null : value.model,
            "startedAt": value.startedAt === undefined ? null : value.startedAt,
            "endedAt": value.endedAt === undefined ? null : value.endedAt,
            "tags": Array.from(value.tags),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Metadata {
        if (this !== Metadata_JsonCodec .lazyInstance.value) {
            return Metadata_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Metadata (
            obj["title"] as string,
            obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] as string,
            obj["workdir"] === undefined || obj["workdir"] === null ? undefined : obj["workdir"] === undefined || obj["workdir"] === null ? undefined : obj["workdir"] as string,
            obj["gitRemote"] === undefined || obj["gitRemote"] === null ? undefined : obj["gitRemote"] === undefined || obj["gitRemote"] === null ? undefined : obj["gitRemote"] as string,
            obj["gitBranch"] === undefined || obj["gitBranch"] === null ? undefined : obj["gitBranch"] === undefined || obj["gitBranch"] === null ? undefined : obj["gitBranch"] as string,
            obj["gitCommit"] === undefined || obj["gitCommit"] === null ? undefined : obj["gitCommit"] === undefined || obj["gitCommit"] === null ? undefined : obj["gitCommit"] as string,
            obj["producer"] as string,
            obj["model"] === undefined || obj["model"] === null ? undefined : obj["model"] === undefined || obj["model"] === null ? undefined : obj["model"] as string,
            obj["startedAt"] === undefined || obj["startedAt"] === null ? undefined : obj["startedAt"] === undefined || obj["startedAt"] === null ? undefined : obj["startedAt"] as string,
            obj["endedAt"] === undefined || obj["endedAt"] === null ? undefined : obj["endedAt"] === undefined || obj["endedAt"] === null ? undefined : obj["endedAt"] as string,
            (obj["tags"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Metadata_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Metadata_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Metadata'
    public baboonTypeIdentifier() {
        return Metadata_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Metadata_JsonCodec())
    public static get instance(): Metadata_JsonCodec {
        return Metadata_JsonCodec.lazyInstance.value
    }
}

export class Metadata_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Metadata, writer: BaboonBinWriter): void {
        if (this !== Metadata_UEBACodec.lazyInstance.value) {
            Metadata_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.title);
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
                if (value.project === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.project);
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
                if (value.workdir === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.workdir);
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
                if (value.gitRemote === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.gitRemote);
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
                if (value.gitBranch === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.gitBranch);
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
                if (value.gitCommit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.gitCommit);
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
                BinTools.writeString(buffer, value.producer);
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
                if (value.model === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.model);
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
                if (value.startedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.startedAt);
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
                if (value.endedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.endedAt);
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
                BinTools.writeI32(buffer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(buffer, item);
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
            BinTools.writeString(writer, value.title);
            if (value.project === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.project);
            }
            if (value.workdir === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.workdir);
            }
            if (value.gitRemote === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.gitRemote);
            }
            if (value.gitBranch === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.gitBranch);
            }
            if (value.gitCommit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.gitCommit);
            }
            BinTools.writeString(writer, value.producer);
            if (value.model === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.model);
            }
            if (value.startedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.startedAt);
            }
            if (value.endedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.endedAt);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Metadata {
        if (this !== Metadata_UEBACodec .lazyInstance.value) {
            return Metadata_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 11);
        if (ctx.useIndices && indexCount !== 11) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const title = BinTools.readString(reader);
        const project = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const workdir = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const gitRemote = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const gitBranch = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const gitCommit = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const producer = BinTools.readString(reader);
        const model = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const startedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const endedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new Metadata(
            title,
            project,
            workdir,
            gitRemote,
            gitBranch,
            gitCommit,
            producer,
            model,
            startedAt,
            endedAt,
            tags,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Metadata_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Metadata_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Metadata'
    public baboonTypeIdentifier() {
        return Metadata_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Metadata_UEBACodec())
    public static get instance(): Metadata_UEBACodec {
        return Metadata_UEBACodec.lazyInstance.value
    }
}