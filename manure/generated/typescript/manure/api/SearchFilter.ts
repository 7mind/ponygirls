import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArtifactKind, ArtifactKind_JsonCodec, ArtifactKind_UEBACodec} from './ArtifactKind.js'
import {Visibility, Visibility_JsonCodec, Visibility_UEBACodec} from './Visibility.js'

export class SearchFilter implements BaboonGeneratedLatest {
    private readonly _visibility: Visibility | undefined;
    private readonly _kind: ArtifactKind | undefined;
    private readonly _createdByUser: string | undefined;
    private readonly _tags: Array<string>;
    private readonly _hostname: string | undefined;
    private readonly _projectPath: string | undefined;

    constructor(visibility: Visibility | undefined, kind: ArtifactKind | undefined, createdByUser: string | undefined, tags: Array<string>, hostname: string | undefined, projectPath: string | undefined) {
        this._visibility = visibility
        this._kind = kind
        this._createdByUser = createdByUser
        this._tags = tags
        this._hostname = hostname
        this._projectPath = projectPath
    }

    public get visibility(): Visibility | undefined {
        return this._visibility;
    }
    public get kind(): ArtifactKind | undefined {
        return this._kind;
    }
    public get createdByUser(): string | undefined {
        return this._createdByUser;
    }
    public get tags(): Array<string> {
        return this._tags;
    }
    public get hostname(): string | undefined {
        return this._hostname;
    }
    public get projectPath(): string | undefined {
        return this._projectPath;
    }

    public toJSON(): Record<string, unknown> {
        return {
            visibility: this._visibility !== undefined ? this._visibility : undefined,
            kind: this._kind !== undefined ? this._kind : undefined,
            createdByUser: this._createdByUser !== undefined ? this._createdByUser : undefined,
            tags: this._tags,
            hostname: this._hostname !== undefined ? this._hostname : undefined,
            projectPath: this._projectPath !== undefined ? this._projectPath : undefined
        };
    }

    public with(overrides: {visibility?: Visibility | undefined; kind?: ArtifactKind | undefined; createdByUser?: string | undefined; tags?: Array<string>; hostname?: string | undefined; projectPath?: string | undefined}): SearchFilter {
        return new SearchFilter(
            'visibility' in overrides ? overrides.visibility! : this._visibility,
            'kind' in overrides ? overrides.kind! : this._kind,
            'createdByUser' in overrides ? overrides.createdByUser! : this._createdByUser,
            'tags' in overrides ? overrides.tags! : this._tags,
            'hostname' in overrides ? overrides.hostname! : this._hostname,
            'projectPath' in overrides ? overrides.projectPath! : this._projectPath
        );
    }

    public static fromPlain(obj: {visibility: Visibility | undefined; kind: ArtifactKind | undefined; createdByUser: string | undefined; tags: Array<string>; hostname: string | undefined; projectPath: string | undefined}): SearchFilter {
        return new SearchFilter(
            obj.visibility,
            obj.kind,
            obj.createdByUser,
            obj.tags,
            obj.hostname,
            obj.projectPath
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchFilter.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchFilter.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchFilter'
    public baboonTypeIdentifier() {
        return SearchFilter.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchFilter.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchFilter.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchFilter.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchFilter_JsonCodec {
        return SearchFilter_JsonCodec.instance
    }
    public static binCodec(): SearchFilter_UEBACodec {
        return SearchFilter_UEBACodec.instance
    }
}

export class SearchFilter_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchFilter): unknown {
        if (this !== SearchFilter_JsonCodec.lazyInstance.value) {
          return SearchFilter_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "visibility": value.visibility === undefined ? null : Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "kind": value.kind === undefined ? null : ArtifactKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "createdByUser": value.createdByUser === undefined ? null : value.createdByUser,
            "tags": Array.from(value.tags),
            "hostname": value.hostname === undefined ? null : value.hostname,
            "projectPath": value.projectPath === undefined ? null : value.projectPath,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchFilter {
        if (this !== SearchFilter_JsonCodec .lazyInstance.value) {
            return SearchFilter_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchFilter (
            obj["visibility"] === undefined || obj["visibility"] === null ? undefined : obj["visibility"] === undefined || obj["visibility"] === null ? undefined : Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]),
            obj["kind"] === undefined || obj["kind"] === null ? undefined : obj["kind"] === undefined || obj["kind"] === null ? undefined : ArtifactKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["createdByUser"] === undefined || obj["createdByUser"] === null ? undefined : obj["createdByUser"] === undefined || obj["createdByUser"] === null ? undefined : obj["createdByUser"] as string,
            (obj["tags"] as unknown[]).map(item => item as string),
            obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] as string,
            obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchFilter_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchFilter_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchFilter'
    public baboonTypeIdentifier() {
        return SearchFilter_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchFilter_JsonCodec())
    public static get instance(): SearchFilter_JsonCodec {
        return SearchFilter_JsonCodec.lazyInstance.value
    }
}

export class SearchFilter_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchFilter, writer: BaboonBinWriter): void {
        if (this !== SearchFilter_UEBACodec.lazyInstance.value) {
            SearchFilter_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.visibility === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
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
                if (value.kind === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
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
                if (value.createdByUser === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.createdByUser);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.hostname === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.hostname);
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
                if (value.projectPath === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.projectPath);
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
            if (value.visibility === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            }
            if (value.kind === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            }
            if (value.createdByUser === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.createdByUser);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.hostname === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.hostname);
            }
            if (value.projectPath === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.projectPath);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchFilter {
        if (this !== SearchFilter_UEBACodec .lazyInstance.value) {
            return SearchFilter_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const visibility = (!BinTools.readBool(reader) ? undefined : Visibility_UEBACodec.instance.decode(ctx, reader));
        const kind = (!BinTools.readBool(reader) ? undefined : ArtifactKind_UEBACodec.instance.decode(ctx, reader));
        const createdByUser = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const hostname = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const projectPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SearchFilter(
            visibility,
            kind,
            createdByUser,
            tags,
            hostname,
            projectPath,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchFilter_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchFilter_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchFilter'
    public baboonTypeIdentifier() {
        return SearchFilter_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchFilter_UEBACodec())
    public static get instance(): SearchFilter_UEBACodec {
        return SearchFilter_UEBACodec.lazyInstance.value
    }
}